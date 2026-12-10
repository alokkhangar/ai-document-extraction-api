package com.example.aidocument.model;

import java.math.BigDecimal;

/**
 * Preserves tax components independently instead of losing jurisdiction detail
 * by combining them during extraction.
 */
public record TaxBreakdown(
        BigDecimal cgstAmount,
        BigDecimal sgstAmount,
        BigDecimal igstAmount,
        BigDecimal otherTaxAmount
) {
    public BigDecimal totalTax() {
        return zeroIfNull(cgstAmount)
                .add(zeroIfNull(sgstAmount))
                .add(zeroIfNull(igstAmount))
                .add(zeroIfNull(otherTaxAmount));
    }

    public BigDecimal getTotalTax() {
        return totalTax();
    }

    private static BigDecimal zeroIfNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
