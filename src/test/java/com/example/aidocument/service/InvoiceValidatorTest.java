package com.example.aidocument.service;

import com.example.aidocument.model.Invoice;
import com.example.aidocument.model.InvoiceItem;
import com.example.aidocument.model.InvoiceValidationResult;
import com.example.aidocument.model.TaxBreakdown;
import com.example.aidocument.model.Vendor;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InvoiceValidatorTest {

    private final InvoiceValidator validator = new InvoiceValidator();

    @Test
    void shouldValidateCorrectInvoice() {
        Invoice invoice = new Invoice(
                new Vendor("ABC Industrial Supplies Pvt. Ltd.", "09ABCDE1234F1Z5"),
                "INV-2026-00124",
                LocalDate.of(2026, 8, 10),
                "XYZ Engineering Works",
                List.of(
                        new InvoiceItem("Mild Steel Sheet 10mm", new BigDecimal("100"), "KG",
                                new BigDecimal("72"), new BigDecimal("7200")),
                        new InvoiceItem("Mild Steel Sheet 6mm", new BigDecimal("150"), "KG",
                                new BigDecimal("68"), new BigDecimal("10200")),
                        new InvoiceItem("Stainless Steel 304", new BigDecimal("50"), "KG",
                                new BigDecimal("245"), new BigDecimal("12250")),
                        new InvoiceItem("Cutting Service", new BigDecimal("10"), "HOUR",
                                new BigDecimal("500"), new BigDecimal("5000"))),
                new BigDecimal("34650"), new BigDecimal("6237"), new BigDecimal("18"),
                new BigDecimal("40887"));

        InvoiceValidationResult result = validator.validate(invoice);
        assertTrue(result.valid());
        assertTrue(result.errors().isEmpty());
    }

    @Test
    void shouldRequireManualReviewWhenInvoiceDateIsMissing() {
        Invoice invoice = new Invoice(
                new Vendor("ABC Traders", "09ABCDE1234F1Z5"),
                "INV-004",
                null,
                "XYZ Engineering",
                List.of(new InvoiceItem("Steel", new BigDecimal("1"), "KG",
                        new BigDecimal("100"), new BigDecimal("100"))),
                new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"));

        InvoiceValidationResult result = validator.validate(invoice);

        assertFalse(result.valid());
        assertTrue(result.errors().stream()
                .anyMatch(error -> error.contains("Invoice date is missing")));
    }

    @Test
    void shouldDetectLineItemAmountMismatch() {
        Invoice invoice = new Invoice(
                new Vendor("ABC Traders", "09ABCDE1234F1Z5"), "INV-001",
                LocalDate.of(2026, 8, 10), "XYZ Engineering",
                List.of(new InvoiceItem("Steel", new BigDecimal("100"), "KG",
                        new BigDecimal("72"), new BigDecimal("72000"))),
                new BigDecimal("72000"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("72000"));

        InvoiceValidationResult result = validator.validate(invoice);
        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(error -> error.contains("Line item amount mismatch")));
    }

    @Test
    void shouldDetectSubtotalMismatch() {
        Invoice invoice = new Invoice(
                new Vendor("ABC Traders", "09ABCDE1234F1Z5"), "INV-002",
                LocalDate.of(2026, 8, 10), "XYZ Engineering",
                List.of(new InvoiceItem("Steel", new BigDecimal("100"), "KG",
                        new BigDecimal("72"), new BigDecimal("7200"))),
                new BigDecimal("8000"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("8000"));

        InvoiceValidationResult result = validator.validate(invoice);
        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(error -> error.contains("Subtotal mismatch")));
    }

    @Test
    void shouldDetectGrandTotalMismatch() {
        Invoice invoice = new Invoice(
                new Vendor("ABC Traders", "09ABCDE1234F1Z5"), "INV-003",
                LocalDate.of(2026, 8, 10), "XYZ Engineering",
                List.of(new InvoiceItem("Steel", new BigDecimal("100"), "KG",
                        new BigDecimal("72"), new BigDecimal("7200"))),
                new BigDecimal("7200"), new BigDecimal("1296"), new BigDecimal("18"),
                new BigDecimal("9000"));

        InvoiceValidationResult result = validator.validate(invoice);
        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(error -> error.contains("Grand total mismatch")));
    }
    @Test
    void shouldValidateIgstWithoutCgstOrSgst() {
        Invoice invoice = new Invoice(
                new Vendor("ABC Traders", "27ABCDE1234F1Z5"),
                "INV-IGST-001",
                LocalDate.of(2026, 8, 10),
                "XYZ Engineering",
                List.of(new InvoiceItem("Steel", BigDecimal.ONE, "KG",
                        new BigDecimal("100"), new BigDecimal("100"))),
                new BigDecimal("100"),
                new TaxBreakdown(BigDecimal.ZERO, BigDecimal.ZERO,
                        new BigDecimal("18"), BigDecimal.ZERO),
                new BigDecimal("118"));

        InvoiceValidationResult result = validator.validate(invoice);

        assertTrue(result.valid(), result.errors().toString());
    }

    @Test
    void shouldRejectIgstTogetherWithCgstOrSgst() {
        Invoice invoice = new Invoice(
                new Vendor("ABC Traders", "27ABCDE1234F1Z5"),
                "INV-MIXED-TAX-001",
                LocalDate.of(2026, 8, 10),
                "XYZ Engineering",
                List.of(new InvoiceItem("Steel", BigDecimal.ONE, "KG",
                        new BigDecimal("100"), new BigDecimal("100"))),
                new BigDecimal("100"),
                new TaxBreakdown(new BigDecimal("9"), new BigDecimal("9"),
                        new BigDecimal("18"), BigDecimal.ZERO),
                new BigDecimal("136"));

        InvoiceValidationResult result = validator.validate(invoice);

        assertFalse(result.valid());
        assertTrue(result.errors().stream()
                .anyMatch(error -> error.contains("IGST cannot be charged together")));
    }

    @Test
    void shouldNotTreatUnknownTaxComponentsAsZero() {
        TaxBreakdown taxes = new TaxBreakdown(
                new BigDecimal("1935"), new BigDecimal("1935"), null, null);

        assertNull(taxes.totalTax());

        Invoice invoice = new Invoice(
                new Vendor("ABC Traders", "27ABCDE1234F1Z5"),
                "INV-TAX-UNKNOWN",
                LocalDate.of(2026, 8, 10),
                "XYZ Engineering",
                List.of(new InvoiceItem("Steel", BigDecimal.ONE, "KG",
                        new BigDecimal("100"), new BigDecimal("100"))),
                new BigDecimal("100"),
                taxes,
                new BigDecimal("3970"));

        InvoiceValidationResult result = validator.validate(invoice);

        assertFalse(result.valid());
        assertTrue(result.errors().stream()
                .anyMatch(error -> error.contains("IGST amount is missing")));
        assertTrue(result.errors().stream()
                .anyMatch(error -> error.contains("Other tax amount is missing")));
        assertFalse(result.errors().stream()
                .anyMatch(error -> error.contains("Grand total mismatch")));
    }

    @Test
    void shouldReturnNullTaxTotalWhenBreakdownIsIncomplete() {
        assertNull(new TaxBreakdown(
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null).totalTax());
    }

    @Test
    void shouldValidateInvoiceWithOnlyCombinedPrintedTaxLine() {
        TaxBreakdown taxes = new TaxBreakdown(
                null, null, null, null, new BigDecimal("3870"));

        assertEquals(new BigDecimal("3870"), taxes.totalTax());

        Invoice invoice = new Invoice(
                new Vendor("NORTHWIND OFFICE SUPPLIES PVT. LTD.", "27AABCN1234F1Z5"),
                "NW-2026-1042",
                LocalDate.of(2026, 12, 10),
                "Apex Technology Services Pvt. Ltd.",
                List.of(
                        new InvoiceItem("Laptop stand - aluminum", new BigDecimal("5"), "",
                                new BigDecimal("1200"), new BigDecimal("6000")),
                        new InvoiceItem("Wireless keyboard", new BigDecimal("3"), "",
                                new BigDecimal("2500"), new BigDecimal("7500")),
                        new InvoiceItem("USB-C docking station", new BigDecimal("2"), "",
                                new BigDecimal("4000"), new BigDecimal("8000"))),
                new BigDecimal("21500"),
                taxes,
                new BigDecimal("25370"));

        InvoiceValidationResult result = validator.validate(invoice);

        assertTrue(result.valid(), result.errors().toString());
        assertTrue(result.errors().isEmpty());
    }

    @Test
    void shouldKeepComponentTaxValidationForExistingBreakdown() {
        TaxBreakdown taxes = new TaxBreakdown(
                new BigDecimal("1935"), new BigDecimal("1935"),
                BigDecimal.ZERO, BigDecimal.ZERO);

        assertEquals(new BigDecimal("3870"), taxes.totalTax());

        Invoice invoice = new Invoice(
                new Vendor("NORTHWIND OFFICE SUPPLIES PVT. LTD.", "27AABCN1234F1Z5"),
                "NW-2026-1042",
                LocalDate.of(2026, 12, 10),
                "Apex Technology Services Pvt. Ltd.",
                List.of(new InvoiceItem("Goods", BigDecimal.ONE, "",
                        new BigDecimal("21500"), new BigDecimal("21500"))),
                new BigDecimal("21500"), taxes, new BigDecimal("25370"));

        assertTrue(validator.validate(invoice).valid());
    }
}
