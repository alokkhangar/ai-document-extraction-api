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
                            // PSM 3 handles automatic page layout. PSM 6 and 11
                            // are also useful for invoices with separated table regions.
                            int[] segmentationModes = angle == 0 ? new int[]{3, 6, 11} : new int[]{3};
                            for (int psm : segmentationModes) {
                                String enhancedText = runOcr(rotatedEnhanced, psm);
                                int enhancedScore = score(enhancedText);
                                if (enhancedScore > bestScore) {
                                    bestText = enhancedText;
                                    bestScore = enhancedScore;
                                    bestVariant = "sharpened-" + angle + "-psm" + psm;
                                }

                                String adaptiveText = runOcr(rotatedAdaptive, psm);
                                int adaptiveScore = score(adaptiveText);
                                if (adaptiveScore > bestScore) {
                                    bestText = adaptiveText;
                                    bestScore = adaptiveScore;
                                    bestVariant = "adaptive-" + angle + "-psm" + psm;
                                }
                            }
                        } finally {
                            if (angle != 0) {
                                rotatedEnhanced.flush();
                                rotatedAdaptive.flush();
                            }
                        }
                    }

                    // Invoice identity is commonly placed in the upper region and
                    // totals near the bottom. Re-read these regions separately so
                    // full-page layout segmentation does not bury small text.
                    if (bestVariant.contains("-0-")) {
                        String headerText = runRegionOcr(enhanced, 0, 0.38);
                        String summaryText = runRegionOcr(enhanced, 0.55, 0.45);
                        if (headerText != null && !headerText.isBlank()) {
                            bestText += "\n\n[HEADER REGION OCR - top 38%]\n" + headerText;
                        }
                        if (summaryText != null && !summaryText.isBlank()) {
                            bestText += "\n\n[FINANCIAL SUMMARY REGION OCR - bottom 45%]\n" + summaryText;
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

    private String runRegionOcr(BufferedImage source, double yFraction, double heightFraction)
            throws TesseractException {
        BufferedImage region = crop(source, yFraction, heightFraction);
        try {
            return runOcr(region, 6);
        } finally {
            region.flush();
        }
    }

    private BufferedImage crop(BufferedImage source, double yFraction, double heightFraction) {
        int y = Math.max(0, Math.min(source.getHeight() - 1,
                (int) Math.round(source.getHeight() * yFraction)));
        int height = Math.max(1, Math.min(source.getHeight() - y,
                (int) Math.round(source.getHeight() * heightFraction)));
        BufferedImage view = source.getSubimage(0, y, source.getWidth(), height);
        BufferedImage copy = new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = copy.createGraphics();
        try {
            graphics.drawImage(view, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return copy;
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
     * Local mean thresholding handles uneven illumination without allocating
     * full-page integral images. The rolling window uses O(width) extra memory.
     */
    private BufferedImage applyAdaptiveThreshold(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        long[] verticalSums = new long[width];
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY);

        for (int y = 0; y < height; y++) {
            int rowToAdd = Math.min(height - 1, y + ADAPTIVE_WINDOW_RADIUS);
            int rowToRemove = y - ADAPTIVE_WINDOW_RADIUS - 1;

            for (int x = 0; x < width; x++) {
                verticalSums[x] += source.getRaster().getSample(x, rowToAdd, 0);
                if (rowToRemove >= 0) {
                    verticalSums[x] -= source.getRaster().getSample(x, rowToRemove, 0);
                }
            }

            int verticalCount = Math.min(height - 1, y + ADAPTIVE_WINDOW_RADIUS)
                    - Math.max(0, y - ADAPTIVE_WINDOW_RADIUS) + 1;
            int right = Math.min(width - 1, ADAPTIVE_WINDOW_RADIUS);
            long horizontalSum = 0;
            for (int x = 0; x <= right; x++) {
                horizontalSum += verticalSums[x];
            }

            for (int x = 0; x < width; x++) {
                int left = Math.max(0, x - ADAPTIVE_WINDOW_RADIUS);
                right = Math.min(width - 1, x + ADAPTIVE_WINDOW_RADIUS);
                int horizontalCount = right - left + 1;
                double localMean = (double) horizontalSum / (verticalCount * horizontalCount);
                double threshold = localMean - 10d;
                int value = source.getRaster().getSample(x, y, 0);
                result.getRaster().setSample(x, y, 0, value > threshold ? 1 : 0);

                int columnToRemove = x - ADAPTIVE_WINDOW_RADIUS;
                int columnToAdd = x + ADAPTIVE_WINDOW_RADIUS + 1;
                if (columnToRemove >= 0) {
                    horizontalSum -= verticalSums[columnToRemove];
                }
                if (columnToAdd < width) {
                    horizontalSum += verticalSums[columnToAdd];
                }
            }
        }
        return result;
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
        int noisySymbols = 0;
        for (int i = 0; i < text.length(); i++) {
            char character = text.charAt(i);
            if (Character.isLetterOrDigit(character)) {
                alphanumeric++;
                if (Character.isLetter(character)) {
                    letters++;
                } else {
                    digits++;
                }
            } else if (!Character.isWhitespace(character)
                    && character != '.' && character != ',' && character != ':'
                    && character != '-' && character != '/' && character != '%'
                    && character != '(' && character != ')') {
                noisySymbols++;
            }
        }

        // Prefer invoice-specific readable anchors over long strings of OCR noise.
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        String[] anchors = {
                "invoice", "gstin", "subtotal", "grand total", "total",
                "cgst", "sgst", "igst", "amount", "quantity",
                "description", "date", "customer", "vendor", "payment"
        };
        int anchorHits = 0;
        for (String anchor : anchors) {
            int index = -1;
            while ((index = lower.indexOf(anchor, index + 1)) >= 0) {
                anchorHits++;
            }
        }

        return alphanumeric + Math.min(letters, digits) * 2
                + anchorHits * 40 - noisySymbols * 2;
    }
}
