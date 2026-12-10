package com.example.aidocument.model.llm;

import java.util.List;

public class InvoiceExtraction {

    public VendorExtraction vendor;
    public String invoiceNumber;
    public String invoiceDate;
    public String customer;
    public List<ItemExtraction> items;

    // Gemini uses -1 for a numeric value it cannot read; conversion maps it to null.
    public Double subtotal;
    public TaxExtraction taxes;
    public Double grandTotal;

    public static class TaxExtraction {
        public Double cgstAmount;
        public Double sgstAmount;
        public Double igstAmount;
        public Double otherTaxAmount;
        public Double combinedTaxAmount;
    }

    public static class VendorExtraction {
        public String name;
        public String gstin;
    }

    public static class ItemExtraction {
        public String description;
        public Double quantity;
        public String unit;
        public Double unitPrice;
        public Double amount;
    }
}