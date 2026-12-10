package com.example.aidocument.model;

import java.math.BigDecimal;

/**
 * Preserves tax components independently instead of losing jurisdiction detail
 * by combining them during extraction.
 *
 * A zero amount means the component was read as zero or identified as not
 * applicable. A null amount means the component could not be read.
 */
public record TaxBreakdown(
        BigDecimal cgstAmount,
        BigDecimal sgstAmount,
        BigDecimal igstAmount,
        BigDecimal otherTaxAmount
) {
    /**
     * Returns null when any component is unknown. Treating an unreadable
     * component as zero would produce a misleading invoice tax total.
     */
    public BigDecimal totalTax() {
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