package com.example.aidocument.service.impl;

import com.example.aidocument.service.OcrService;
import net.sourceforge.tess4j.ITessAPI;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.ConvolveOp;
import java.awt.image.Kernel;
import java.io.IOException;

@Service
public class TesseractOcrServiceImpl implements OcrService {

    private static final float OCR_DPI = 300;
    private static final int UPSCALE_FACTOR = 2;

    private final String tessdataPath;
    private final String language;

    public TesseractOcrServiceImpl(
            @Value("${app.ocr.tesseract-data-path}") String tessdataPath,
            @Value("${app.ocr.language:eng}") String language) {
        this.tessdataPath = tessdataPath;
        this.language = language;
    }

    @Override
    public String extractText(PDDocument document) {
        PDFRenderer renderer = new PDFRenderer(document);
        StringBuilder extractedText = new StringBuilder();

        try {
            for (int page = 0; page < document.getNumberOfPages(); page++) {
                BufferedImage rendered = renderer.renderImageWithDPI(page, OCR_DPI, ImageType.GRAY);
                BufferedImage enhanced = null;
                BufferedImage binary = null;

                try {
                    enhanced = upscaleAndSharpen(rendered);
                    binary = applyOtsuThreshold(enhanced);

                    String enhancedText = runOcr(enhanced, ITessAPI.TessPageSegMode.PSM_AUTO);
                    String binaryText = runOcr(binary, ITessAPI.TessPageSegMode.PSM_AUTO);

                    String bestText = score(binaryText) > score(enhancedText)
                            ? binaryText : enhancedText;

                    if (bestText != null && !bestText.isBlank()) {
                        extractedText.append(bestText).append(System.lineSeparator());
                    }
                } finally {
                    rendered.flush();
                    if (enhanced != null) {
                        enhanced.flush();
                    }
                    if (binary != null) {
                        binary.flush();
                    }
                }
            }
        } catch (TesseractException | IOException e) {
            throw new IllegalStateException(
                    "OCR processing failed. Verify Tesseract installation and tessdata configuration.", e);
        }

        return extractedText.toString().trim();
    }

    private String runOcr(BufferedImage image, int pageSegmentationMode)
            throws TesseractException {
        Tesseract tesseract = new Tesseract();
        tesseract.setDatapath(tessdataPath);
        tesseract.setLanguage(language);
        tesseract.setPageSegMode(pageSegmentationMode);
        tesseract.setTessVariable("preserve_interword_spaces", "1");
        return tesseract.doOCR(image);
    }

    /**
     * Enlarges the rendered page and applies a mild sharpening filter.
     * Upscaling improves processing of small glyphs but cannot restore detail
     * that was absent from the original scan.
     */
    private BufferedImage upscaleAndSharpen(BufferedImage source) {
        int width = source.getWidth() * UPSCALE_FACTOR;
        int height = source.getHeight() * UPSCALE_FACTOR;
        BufferedImage enlarged = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);

        Graphics2D graphics = enlarged.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }

        float[] sharpenKernel = {
                0f, -1f, 0f,
                -1f, 5f, -1f,
                0f, -1f, 0f
        };
        Kernel kernel = new Kernel(3, 3, sharpenKernel);
        return new ConvolveOp(kernel, ConvolveOp.EDGE_NO_OP, null).filter(enlarged, null);
    }

    /**
     * Computes a global Otsu threshold and creates a black-and-white OCR variant.
     */
    private BufferedImage applyOtsuThreshold(BufferedImage source) {
        int[] histogram = new int[256];
        int width = source.getWidth();
        int height = source.getHeight();

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                histogram[source.getRaster().getSample(x, y, 0)]++;
            }
        }

        int total = width * height;
        long sum = 0;
        for (int i = 0; i < histogram.length; i++) {
            sum += (long) i * histogram[i];
        }

        long backgroundSum = 0;
        int backgroundWeight = 0;
        double maxVariance = -1;
        int threshold = 127;

        for (int i = 0; i < histogram.length; i++) {
            backgroundWeight += histogram[i];
            if (backgroundWeight == 0) {
                continue;
            }

            int foregroundWeight = total - backgroundWeight;
            if (foregroundWeight == 0) {
                break;
            }

            backgroundSum += (long) i * histogram[i];
            double backgroundMean = (double) backgroundSum / backgroundWeight;
            double foregroundMean = (double) (sum - backgroundSum) / foregroundWeight;
            double difference = backgroundMean - foregroundMean;
            double variance = (double) backgroundWeight * foregroundWeight
                    * difference * difference;

            if (variance > maxVariance) {
                maxVariance = variance;
                threshold = i;
            }
        }

        BufferedImage binary = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int value = source.getRaster().getSample(x, y, 0);
                binary.getRaster().setSample(x, y, 0, value > threshold ? 1 : 0);
            }
        }
        return binary;
    }

    private int score(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }

        int alphanumeric = 0;
        int letters = 0;
        int digits = 0;
        for (int i = 0; i < text.length(); i++) {
            char character = text.charAt(i);
            if (Character.isLetterOrDigit(character)) {
                alphanumeric++;
                if (Character.isLetter(character)) {
                    letters++;
                } else {
                    digits++;
                }
            }
        }

        // Prefer readable content, with a modest preference for text containing
        // both words and numeric values typical of invoices.
        return alphanumeric + Math.min(letters, digits) * 2;
    }
}
