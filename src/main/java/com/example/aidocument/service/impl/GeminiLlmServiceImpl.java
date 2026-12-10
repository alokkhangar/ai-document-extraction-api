package com.example.aidocument.service.impl;

import com.example.aidocument.model.Invoice;
import com.example.aidocument.model.InvoiceItem;
import com.example.aidocument.model.TaxBreakdown;
import com.example.aidocument.model.Vendor;
import com.example.aidocument.model.llm.InvoiceExtraction;
import com.example.aidocument.service.LlmService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.genai.Client;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.Schema;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

@Service
@Profile("gemini")
public class GeminiLlmServiceImpl implements LlmService {

    private static final double MISSING_NUMBER = -1d;

    private final Client geminiClient;
    private final ObjectMapper objectMapper;

    public GeminiLlmServiceImpl(Client geminiClient, ObjectMapper objectMapper) {
        this.geminiClient = geminiClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public Invoice extractInvoice(String documentText) {
        if (documentText == null || documentText.isBlank()) {
            throw new IllegalArgumentException("Document text cannot be empty");
        }

        String prompt = buildPrompt(documentText);
        GenerateContentConfig config = GenerateContentConfig.builder()
                .responseMimeType("application/json")
                .responseSchema(buildInvoiceSchema())
                .candidateCount(1)
                .build();

        GenerateContentResponse response = geminiClient.models.generateContent(
                "gemini-3.6-flash", prompt, config);

        String json = response.text();
        if (json == null || json.isBlank()) {
            throw new IllegalStateException("Gemini returned an empty response");
        }

        try {
            InvoiceExtraction extraction = objectMapper.readValue(json, InvoiceExtraction.class);
            return convertToInvoice(extraction);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to parse Gemini invoice response", e);
        }
    }

    private String buildPrompt(String documentText) {
        return """
                You are a conservative invoice data extraction system. Accuracy is more important than filling every field.

                Extract invoice information only from the supplied document text.
                Never invent, infer, recalculate, normalize, or silently correct a value.
                Preserve invoice number and vendor name exactly as printed where legible.
                Extract every line item and preserve the printed quantity, unit price, and line amount.
                Read subtotal and grand total from their explicitly labelled printed fields.
                Do not substitute a tax amount for subtotal or grand total.
                Do not derive subtotal or grand total from line items when the printed total is missing or unreadable.
                Convert a readable invoice date to yyyy-MM-dd.

                Tax extraction:
                - Extract CGST, SGST, and IGST as separate amounts when printed.
                - Use 0 only when the document clearly indicates that a tax component is not applicable or its amount is explicitly zero.
                - Put other separately labelled tax amounts (for example cess) in otherTaxAmount.
                - Never put the combined tax total into CGST, SGST, or IGST.
                - If a numeric value is missing or unreadable, return -1. Do not use 0 to represent unreadable data.

                Numeric fields:
                - Return the printed numeric value as a JSON number.
                - Return -1 for any missing or unreadable numeric value, including item quantity, unit price, item amount, subtotal, tax component, and grand total.
                - Do not calculate or correct financial values.

                Document text:
                %s
                """.formatted(documentText);
    }

    private Schema numberSchema() {
        return Schema.builder().type("NUMBER").build();
    }

    private Schema buildInvoiceSchema() {
        Schema itemSchema = Schema.builder()
                .type("OBJECT")
                .properties(ImmutableMap.of(
                        "description", Schema.builder().type("STRING").build(),
                        "quantity", numberSchema(),
                        "unit", Schema.builder().type("STRING").build(),
                        "unitPrice", numberSchema(),
                        "amount", numberSchema()))
                .required(ImmutableList.of("description", "quantity", "unit", "unitPrice", "amount"))
                .build();

        Schema vendorSchema = Schema.builder()
                .type("OBJECT")
                .properties(ImmutableMap.of(
                        "name", Schema.builder().type("STRING").build(),
                        "gstin", Schema.builder().type("STRING").build()))
                .required(ImmutableList.of("name", "gstin"))
                .build();

        Schema taxesSchema = Schema.builder()
                .type("OBJECT")
                .properties(ImmutableMap.of(
                        "cgstAmount", numberSchema(),
                        "sgstAmount", numberSchema(),
                        "igstAmount", numberSchema(),
                        "otherTaxAmount", numberSchema()))
                .required(ImmutableList.of(
                        "cgstAmount", "sgstAmount", "igstAmount", "otherTaxAmount"))
                .build();

        return Schema.builder()
                .type("OBJECT")
                .properties(ImmutableMap.of(
                        "vendor", vendorSchema,
                        "invoiceNumber", Schema.builder().type("STRING").build(),
                        "invoiceDate", Schema.builder().type("STRING").build(),
                        "customer", Schema.builder().type("STRING").build(),
                        "items", Schema.builder().type("ARRAY").items(itemSchema).build(),
                        "subtotal", numberSchema(),
                        "taxes", taxesSchema,
                        "grandTotal", numberSchema()))
                .required(ImmutableList.of(
                        "vendor", "invoiceNumber", "invoiceDate", "customer", "items",
                        "subtotal", "taxes", "grandTotal"))
                .build();
    }

    private Invoice convertToInvoice(InvoiceExtraction extraction) {
        if (extraction.vendor == null) {
            throw new IllegalStateException("Gemini response does not contain vendor information");
        }
        if (extraction.items == null) {
            throw new IllegalStateException("Gemini response does not contain invoice items");
        }

        Vendor vendor = new Vendor(extraction.vendor.name, extraction.vendor.gstin);
        List<InvoiceItem> items = extraction.items.stream()
                .map(item -> new InvoiceItem(
                        item.description,
                        toBigDecimal(item.quantity),
                        item.unit,
                        toBigDecimal(item.unitPrice),
                        toBigDecimal(item.amount)))
                .toList();

        TaxBreakdown taxes = extraction.taxes == null ? null : new TaxBreakdown(
                toBigDecimal(extraction.taxes.cgstAmount),
                toBigDecimal(extraction.taxes.sgstAmount),
                toBigDecimal(extraction.taxes.igstAmount),
                toBigDecimal(extraction.taxes.otherTaxAmount));

        return new Invoice(
                vendor,
                extraction.invoiceNumber,
                parseInvoiceDate(extraction.invoiceDate),
                extraction.customer,
                items,
                toBigDecimal(extraction.subtotal),
                taxes,
                toBigDecimal(extraction.grandTotal));
    }

    private BigDecimal toBigDecimal(Double value) {
        if (value == null || value == MISSING_NUMBER) {
            return null;
        }
        return BigDecimal.valueOf(value);
    }

    private LocalDate parseInvoiceDate(String invoiceDate) {
        if (invoiceDate == null || invoiceDate.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(invoiceDate.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}