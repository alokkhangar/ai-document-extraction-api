package com.example.aidocument.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record Invoice(

        @NotNull
        @Valid
        Vendor vendor,

        @NotBlank
        String invoiceNumber,

        @NotNull
        LocalDate invoiceDate,

        @NotBlank
        String customer,

        @NotNull
        @Valid
        List<InvoiceItem> items,

        @PositiveOrZero
        BigDecimal subtotal,

        @Valid
        TaxBreakdown taxes,

        @PositiveOrZero
        BigDecimal grandTotal
) {
    /**
     * Backward-compatible constructor for callers using the previous flat tax model.
     * The old combined tax amount is retained as otherTaxAmount rather than
     * incorrectly assigning it to CGST, SGST, or IGST.
     */
    public Invoice(Vendor vendor, String invoiceNumber, LocalDate invoiceDate,
                   String customer, List<InvoiceItem> items, BigDecimal subtotal,
                   BigDecimal taxAmount, BigDecimal taxRate, BigDecimal grandTotal) {
        this(vendor, invoiceNumber, invoiceDate, customer, items, subtotal,
                taxAmount == null ? null : new TaxBreakdown(
                        BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, taxAmount),
                grandTotal);
    }

    /**
     * Compatibility accessor for consumers that still need a combined tax value.
     * The canonical response also exposes the individual tax components in taxes.
     */
    public BigDecimal taxAmount() {
        return taxes == null ? null : taxes.totalTax();
    }

    public BigDecimal getTaxAmount() {
        return taxAmount();
    }
}