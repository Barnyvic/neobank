package com.vaultpay.transaction.enums;

public enum StatementExportFormat {
    CSV,
    PDF;

    /** Accepts "csv", "CSV", "Pdf"...; the API documents lower-case values and even defaults to "csv". */
    public static StatementExportFormat from(String value) {
        if (value == null) {
            throw new IllegalArgumentException("format is required");
        }
        return StatementExportFormat.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
    }
}
