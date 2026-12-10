package com.example.aidocument.service;

import com.example.aidocument.model.Invoice;
import com.example.aidocument.model.InvoiceItem;
import com.example.aidocument.model.InvoiceValidationResult;
import com.example.aidocument.model.TaxBreakdown;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Service
public class InvoiceValidator {

    private static final BigDecimal TOLERANCE = new BigDecimal("0.01");

    public InvoiceValidationResult validate(Invoice invoice) {
        List<String> errors = new ArrayList<>();

        if (invoice == null) {
            errors.add("Invoice cannot be null");
            return new InvoiceValidationResult(false, errors);
        }

        if (invoice.invoiceDate() == null) {
            errors.add("Invoice date is missing or could not be read; manual review required");
        }

        validateLineItems(invoice, errors);
        validateSubtotal(invoice, errors);
        validateTax(invoice.taxes(), errors);
        validateGrandTotal(invoice, errors);

        return new InvoiceValidationResult(errors.isEmpty(), errors);
    }

    private void validateLineItems(Invoice invoice, List<String> errors) {
        if (invoice.items() == null || invoice.items().isEmpty()) {
            errors.add("Invoice must contain at least one item");
            return;
        }

        BigDecimal calculatedSubtotal = BigDecimal.ZERO;
        boolean allLineAmountsAvailable = true;

        for (InvoiceItem item : invoice.items()) {
            if (item == null) {
                errors.add("Invoice contains an empty line item");
                allLineAmountsAvailable = false;
                continue;
            }
            if (item.quantity() == null || item.unitPrice() == null || item.amount() == null) {
                errors.add("Line item has missing quantity, unit price, or amount: " + item.description());
                allLineAmountsAvailable = false;
                continue;
            }
            if (item.quantity().signum() < 0 || item.unitPrice().signum() < 0 || item.amount().signum() < 0) {
                errors.add("Line item contains a negative numeric value: " + item.description());
                allLineAmountsAvailable = false;
                continue;
            }

            BigDecimal calculatedAmount = item.quantity().multiply(item.unitPrice());
            if (calculatedAmount.subtract(item.amount()).abs().compareTo(TOLERANCE) > 0) {
                errors.add("Line item amount mismatch for: " + item.description());
            }
            calculatedSubtotal = calculatedSubtotal.add(item.amount());
        }

        if (allLineAmountsAvailable && invoice.subtotal() != null
                && calculatedSubtotal.subtract(invoice.subtotal()).abs().compareTo(TOLERANCE) > 0) {
            errors.add("Subtotal mismatch. Expected: " + calculatedSubtotal
                    + ", Actual: " + invoice.subtotal());
        }
    }

    private void validateSubtotal(Invoice invoice, List<String> errors) {
        if (invoice.subtotal() == null) {
            errors.add("Subtotal is missing or could not be read; manual review required");
        } else if (invoice.subtotal().signum() < 0) {
            errors.add("Subtotal cannot be negative");
        }
    }

    private void validateTax(TaxBreakdown taxes, List<String> errors) {
        if (taxes == null) {
            errors.add("Tax breakdown is missing; manual review required");
            return;
        }

        if (taxes.combinedTaxAmount() != null) {
            if (taxes.combinedTaxAmount().signum() < 0) {
                errors.add("Combined tax amount cannot be negative");
            }
            // A single printed tax line does not establish CGST/SGST/IGST allocation.
            // Do not require or invent component amounts in this case.
            return;
        }

        validateTaxComponent("CGST", taxes.cgstAmount(), errors);
        validateTaxComponent("SGST", taxes.sgstAmount(), errors);
        validateTaxComponent("IGST", taxes.igstAmount(), errors);
        validateTaxComponent("Other tax", taxes.otherTaxAmount(), errors);

        if (taxes.igstAmount() != null && taxes.igstAmount().signum() > 0
                && ((taxes.cgstAmount() != null && taxes.cgstAmount().signum() > 0)
                || (taxes.sgstAmount() != null && taxes.sgstAmount().signum() > 0))) {
            errors.add("IGST cannot be charged together with CGST or SGST on the same invoice supply");
        }
    }

    private void validateTaxComponent(String label, BigDecimal amount, List<String> errors) {
        if (amount == null) {
            errors.add(label + " amount is missing or could not be read; manual review required");
        } else if (amount.signum() < 0) {
            errors.add(label + " amount cannot be negative");
        }
    }

    private void validateGrandTotal(Invoice invoice, List<String> errors) {
        if (invoice.grandTotal() == null) {
            errors.add("Grand total is missing or could not be read; manual review required");
            return;
        }
        if (invoice.grandTotal().signum() < 0) {
            errors.add("Grand total cannot be negative");
            return;
        }
        if (invoice.subtotal() == null || invoice.taxes() == null
                || invoice.taxes().totalTax() == null) {
            return;
        }

        BigDecimal expectedGrandTotal = invoice.subtotal().add(invoice.taxes().totalTax());
        if (expectedGrandTotal.subtract(invoice.grandTotal()).abs().compareTo(TOLERANCE) > 0) {
            errors.add("Grand total mismatch. Expected: " + expectedGrandTotal
                    + ", Actual: " + invoice.grandTotal());
        }
    }
}