package com.example.aidocument.service.impl;

import com.example.aidocument.service.OcrService;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.ConvolveOp;
import java.awt.image.Kernel;
import java.io.IOException;

@Service
public class TesseractOcrServiceImpl implements OcrService {

    private static final Logger log = LoggerFactory.getLogger(TesseractOcrServiceImpl.class);
    private static final float OCR_DPI = 300;
    private static final int UPSCALE_FACTOR = 2;
    private static final int ADAPTIVE_WINDOW_RADIUS = 15;
    private static final double ADAPTIVE_THRESHOLD_FACTOR = 0.20;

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
                BufferedImage adaptive = null;

                try {
                    enhanced = upscaleAndSharpen(rendered);
                    adaptive = applyAdaptiveThreshold(enhanced);

                    String bestText = "";
                    String bestVariant = "none";
                    int bestScore = 0;

                    // Try common scan orientations. Rotation is performed on the
                    // already enhanced image to avoid repeatedly processing the source.
                    for (int angle : new int[]{0, 90, 270}) {
                        BufferedImage rotatedEnhanced = angle == 0 ? enhanced : rotate(enhanced, angle);
                        BufferedImage rotatedAdaptive = angle == 0 ? adaptive : rotate(adaptive, angle);
                        try {
                            String enhancedText = runOcr(rotatedEnhanced, 3);
                            int enhancedScore = score(enhancedText);
                            if (enhancedScore > bestScore) {
                                bestText = enhancedText;
                                bestScore = enhancedScore;
                                bestVariant = "sharpened-" + angle;
                            }

                            String adaptiveText = runOcr(rotatedAdaptive, 3);
                            int adaptiveScore = score(adaptiveText);
                            if (adaptiveScore > bestScore) {
                                bestText = adaptiveText;
                                bestScore = adaptiveScore;
                                bestVariant = "adaptive-" + angle;
                            }
                        } finally {
                            if (angle != 0) {
                                rotatedEnhanced.flush();
                                rotatedAdaptive.flush();
                            }
                        }
                    }

                    log.info("OCR page {} selected variant={} textLength={} score={}",
                            page + 1, bestVariant, bestText.length(), bestScore);

                    if (!bestText.isBlank()) {
                        extractedText.append(bestText).append(System.lineSeparator());
                    }
                } finally {
                    rendered.flush();
                    if (enhanced != null) {
                        enhanced.flush();
                    }
                    if (adaptive != null) {
                        adaptive.flush();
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
        // BufferedImage OCR input has no reliable physical DPI metadata.
        tesseract.setVariable("user_defined_dpi", String.valueOf((int) (OCR_DPI * UPSCALE_FACTOR)));
        return tesseract.doOCR(image);
    }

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
     * Local mean/variance thresholding handles uneven illumination better than
     * one global threshold. Integral images keep the operation linear in pixels.
     */
    private BufferedImage applyAdaptiveThreshold(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        long[][] sum = new long[height + 1][width + 1];
        long[][] squaredSum = new long[height + 1][width + 1];

        for (int y = 1; y <= height; y++) {
            long rowSum = 0;
            long rowSquaredSum = 0;
            for (int x = 1; x <= width; x++) {
                int value = source.getRaster().getSample(x - 1, y - 1, 0);
                rowSum += value;
                rowSquaredSum += (long) value * value;
                sum[y][x] = sum[y - 1][x] + rowSum;
                squaredSum[y][x] = squaredSum[y - 1][x] + rowSquaredSum;
            }
        }

        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY);
        for (int y = 0; y < height; y++) {
            int top = Math.max(0, y - ADAPTIVE_WINDOW_RADIUS);
            int bottom = Math.min(height - 1, y + ADAPTIVE_WINDOW_RADIUS);
            for (int x = 0; x < width; x++) {
                int left = Math.max(0, x - ADAPTIVE_WINDOW_RADIUS);
                int right = Math.min(width - 1, x + ADAPTIVE_WINDOW_RADIUS);
                long area = (long) (right - left + 1) * (bottom - top + 1);

                long localSum = rectangleSum(sum, left, top, right, bottom);
                long localSquaredSum = rectangleSum(squaredSum, left, top, right, bottom);
                double mean = (double) localSum / area;
                double variance = Math.max(0d, (double) localSquaredSum / area - mean * mean);
                double standardDeviation = Math.sqrt(variance);
                double threshold = mean * (1d - ADAPTIVE_THRESHOLD_FACTOR
                        * (1d - standardDeviation / 128d));
                int value = source.getRaster().getSample(x, y, 0);
                result.getRaster().setSample(x, y, 0, value > threshold ? 1 : 0);
            }
        }
        return result;
    }

    private long rectangleSum(long[][] integral, int left, int top, int right, int bottom) {
        int x1 = left;
        int y1 = top;
        int x2 = right + 1;
        int y2 = bottom + 1;
        return integral[y2][x2] - integral[y1][x2]
                - integral[y2][x1] + integral[y1][x1];
    }

    private BufferedImage rotate(BufferedImage source, int angle) {
        boolean quarterTurn = angle == 90 || angle == 270;
        int width = quarterTurn ? source.getHeight() : source.getWidth();
        int height = quarterTurn ? source.getWidth() : source.getHeight();
        BufferedImage rotated = new BufferedImage(width, height, source.getType());

        Graphics2D graphics = rotated.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            AffineTransform transform = new AffineTransform();
            if (angle == 90) {
                transform.translate(width, 0);
                transform.rotate(Math.PI / 2);
            } else if (angle == 270) {
                transform.translate(0, height);
                transform.rotate(-Math.PI / 2);
            }
            graphics.drawImage(source, transform, null);
        } finally {
            graphics.dispose();
        }
        return rotated;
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
        return alphanumeric + Math.min(letters, digits) * 2;
    }
}
