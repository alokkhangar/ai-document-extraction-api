package com.example.aidocument.model;

import java.math.BigDecimal;

/**
 * Preserves printed tax components independently. combinedTaxAmount is used
 * only when the source provides a single combined tax line without a breakdown.
 */
public record TaxBreakdown(
        BigDecimal cgstAmount,
        BigDecimal sgstAmount,
        BigDecimal igstAmount,
        BigDecimal otherTaxAmount,
        BigDecimal combinedTaxAmount
) {
    /** Backward-compatible constructor for invoices with component-level taxes. */
    public TaxBreakdown(BigDecimal cgstAmount, BigDecimal sgstAmount,
                       BigDecimal igstAmount, BigDecimal otherTaxAmount) {
        this(cgstAmount, sgstAmount, igstAmount, otherTaxAmount, null);
    }

    /**
     * Prefer an explicitly extracted combined tax total. Otherwise return the
     * component sum only when every component is known.
     */
    public BigDecimal totalTax() {
        if (combinedTaxAmount != null) {
            return combinedTaxAmount;
        }
        if (cgstAmount == null || sgstAmount == null
                || igstAmount == null || otherTaxAmount == null) {
            return null;
        }
        return cgstAmount.add(sgstAmount).add(igstAmount).add(otherTaxAmount);
    }

    public BigDecimal getTotalTax() {
        return totalTax();
    }
}