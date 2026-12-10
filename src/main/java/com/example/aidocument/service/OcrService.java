package com.example.aidocument.service;

import org.apache.pdfbox.pdmodel.PDDocument;

public interface OcrService {

    String extractText(PDDocument document);
}
