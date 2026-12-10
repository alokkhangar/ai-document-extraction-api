package com.example.aidocument.service.impl;

import com.example.aidocument.dto.InvoiceExtractionResponse;
import com.example.aidocument.dto.PdfExtractionResponse;
import com.example.aidocument.model.Invoice;
import com.example.aidocument.model.InvoiceValidationResult;
import com.example.aidocument.service.ConfidenceService;
import com.example.aidocument.service.DocumentService;
import com.example.aidocument.service.InvoiceValidator;
import com.example.aidocument.service.LlmService;
import com.example.aidocument.service.OcrService;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@Service
public class DocumentServiceImpl implements DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentServiceImpl.class);

    private static final String PDF_CONTENT_TYPE = "application/pdf";
    private final LlmService llmService;
    private final InvoiceValidator invoiceValidator;
    private final ConfidenceService confidenceService;
    private final OcrService ocrService;
    private final boolean ocrDiagnosticsEnabled;

    public DocumentServiceImpl(
            LlmService llmService,
            InvoiceValidator invoiceValidator,
            ConfidenceService confidenceService,
            OcrService ocrService,
            @Value(\"${app.ocr.diagnostics.enabled:false}\") boolean ocrDiagnosticsEnabled) {
        this.llmService = llmService;
        this.invoiceValidator = invoiceValidator;
        this.confidenceService = confidenceService;
        this.ocrService = ocrService;
        this.ocrDiagnosticsEnabled = ocrDiagnosticsEnabled;
    }

    @Override
    public PdfExtractionResponse extractText(MultipartFile file) {
        validateFile(file);
        try {
            byte[] pdfBytes = file.getBytes();
            try (PDDocument document = Loader.loadPDF(pdfBytes)) {
                String text = extractTextWithOcrFallback(document);
                return new PdfExtractionResponse(
                        file.getOriginalFilename(), document.getNumberOfPages(), text);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to extract text from PDF", e);
        }
    }

    @Override
    public InvoiceExtractionResponse extractInvoice(MultipartFile file) {
        validateFile(file);
        try {
            byte[] pdfBytes = file.getBytes();
            try (PDDocument document = Loader.loadPDF(pdfBytes)) {
                String text = extractTextWithOcrFallback(document);
                if (text == null || text.isBlank()) {
                    throw new IllegalArgumentException(
                            "PDF contains no readable text. Check the scan quality and OCR language configuration.");
                }

                Invoice invoice = llmService.extractInvoice(text);
                InvoiceValidationResult validation = invoiceValidator.validate(invoice);
                boolean reviewRequired = !validation.valid();
                String status = reviewRequired ? "REVIEW_REQUIRED" : "COMPLETED";
                double confidenceScore = confidenceService.calculate(validation);
                List<String> reviewReasons = reviewRequired
                        ? validation.errors() : List.of();

                return new InvoiceExtractionResponse(
                        invoice, validation, status, reviewRequired,
                        confidenceScore, reviewReasons);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to process PDF", e);
        }
    }

    private String extractTextWithOcrFallback(PDDocument document) {
        try {
            String text = new PDFTextStripper().getText(document);
            if (text != null && !text.isBlank()) {
                return text;
            }

            String ocrText = ocrService.extractText(document);
            if (ocrDiagnosticsEnabled) {
                log.warn(\"OCR diagnostic output enabled. Extracted document text may contain sensitive information:\\n{}\", ocrText);
            } else {
                log.debug(\"OCR fallback completed; extracted {} characters\", ocrText == null ? 0 : ocrText.length());
            }
            return ocrText;
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read PDF content", e);
        }
    }

    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("PDF file cannot be empty");
        }
        if (!PDF_CONTENT_TYPE.equalsIgnoreCase(file.getContentType())) {
            throw new IllegalArgumentException("Only PDF files are supported");
        }
    }
}
