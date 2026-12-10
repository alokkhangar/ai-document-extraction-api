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

                Extract invoice information only from the supplied OCR text. OCR may separate table labels and values
                because columns or page regions were read in different passes. Use nearby row order and column context
                only when the relationship is unambiguous. Never pair an amount with a label merely because it is nearby.

                Header and identity:
                - Extract vendor name from the issuer/supplier header, not the buyer/customer block.
                - GSTIN alone is not a vendor name.
                - Preserve invoice number exactly as printed where legible. If OCR characters are ambiguous, do not guess.
                - Convert a readable invoice date to yyyy-MM-dd.

                Line-item table:
                - Treat the table as distinct columns: Description, Qty, Unit Price, and Amount. Extract each value
                  from the correct column in the same horizontal row; never interchange Unit Price and Amount.
                - Read the Unit Price cell directly. Do not derive unitPrice by dividing Amount by Qty, and do not
                  copy a value from the Amount column into unitPrice.
                - Read the Amount cell directly. Do not calculate, repair, or replace a printed amount.
                - For every row, use Qty × Unit Price = Amount only as a consistency check after reading all three
                  printed cells independently. Arithmetic may help identify a likely OCR digit error, but it must not
                  override the visible OCR evidence or be used to invent a value.
                - When OCR text is flattened or columns are separated, reconstruct rows using the table's column
                  order and the sequence of values. Keep the value sequences aligned by row: the first Qty, first
                  Unit Price, and first Amount belong to the first description, and so on, only when the sequences
                  have the same row count and order.
                - Pay particular attention to visually similar digits in prices (for example 2,200.00 vs 2,500.00).
                  Re-examine the OCR text and any repeated/region OCR evidence before choosing a digit.
                - If the correct column or row association, or a digit in the printed value, remains ambiguous, return
                  -1 for that numeric field rather than guessing.

                Invoice totals:
                - Read subtotal and grand total from their explicitly labelled printed fields.
                - Do not substitute an item amount or tax amount for subtotal or grand total.
                - OCR may list labels first and then amounts in a separate column. Pair values by the same table row/order
                  only if the complete sequence is unambiguous.
                - Do not derive subtotal or grand total from line items or taxes.

                Tax extraction:
                - If the invoice prints a single combined line such as "Tax (18%): INR 3870.00" without a
                  component breakdown, put that exact printed amount in combinedTaxAmount.
                - In that case set cgstAmount, sgstAmount, igstAmount, and otherTaxAmount to -1 (unknown).
                - Do not classify a combined GST/tax total as otherTaxAmount.
                - If the invoice prints a component breakdown, extract CGST, SGST, and IGST separately when printed,
                  and set combinedTaxAmount to -1.
                - For an intra-state invoice where CGST and SGST are explicitly shown, set IGST to 0 because it is
                  not applicable. For an inter-state invoice where IGST is explicitly shown, set CGST and SGST to 0.
                - Set otherTaxAmount to 0 only when no additional tax component is shown or indicated.
                - If a tax component is shown but its amount is unreadable, return -1 for that component.
                - Never infer a tax amount by copying another component or multiplying a tax rate.
                - Never put a combined tax total into CGST, SGST, or IGST.

                Numeric fields:
                - Return printed numeric values as JSON numbers, without currency symbols or grouping separators.
                - Return -1 for missing or unreadable numeric values, including item quantity, unit price, item amount,
                  subtotal, tax component, and grand total. Conversion maps -1 to null.
                - Use 0 only for a printed zero or a tax component that is clearly not applicable under the rules above.

                Return only the required JSON object matching the schema.

                OCR document text:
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
                        "otherTaxAmount", numberSchema(),
                        "combinedTaxAmount", numberSchema()))
                .required(ImmutableList.of(
                        "cgstAmount", "sgstAmount", "igstAmount", "otherTaxAmount", "combinedTaxAmount"))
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
                toBigDecimal(extraction.taxes.otherTaxAmount),
                toBigDecimal(extraction.taxes.combinedTaxAmount));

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