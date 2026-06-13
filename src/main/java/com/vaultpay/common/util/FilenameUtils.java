package com.vaultpay.common.util;

public final class FilenameUtils {

    private FilenameUtils() {
    }

    public static String sanitizeForFilename(String value) {
        if (value == null || value.isBlank()) {
            return "statement";
        }
        String sanitized = value.trim().toLowerCase().replaceAll("[^a-z0-9]+", "-");
        sanitized = sanitized.replaceAll("^-+|-+$", "");
        return sanitized.isBlank() ? "statement" : sanitized;
    }
}
