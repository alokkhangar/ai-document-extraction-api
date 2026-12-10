package com.example.aidocument.service.impl;

import com.example.aidocument.service.OcrService;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.awt.image.BufferedImage;

@Service
public class TesseractOcrServiceImpl implements OcrService {

    private static final float OCR_DPI = 300;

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
        Tesseract tesseract = new Tesseract();
        tesseract.setDatapath(tessdataPath);
        tesseract.setLanguage(language);

        PDFRenderer renderer = new PDFRenderer(document);
        StringBuilder extractedText = new StringBuilder();

        try {
            for (int page = 0; page < document.getNumberOfPages(); page++) {
                BufferedImage image = renderer.renderImageWithDPI(page, OCR_DPI, ImageType.GRAY);
                try {
                    String pageText = tesseract.doOCR(image);
                    if (pageText != null && !pageText.isBlank()) {
                        extractedText.append(pageText).append(System.lineSeparator());
                    }
                } finally {
                    image.flush();
                }
            }
        } catch (TesseractException | java.io.IOException e) {
            throw new IllegalStateException("OCR processing failed. Verify Tesseract installation and tessdata configuration.", e);
        }

        return extractedText.toString().trim();
    }
}
