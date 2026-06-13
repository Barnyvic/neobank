package com.vaultpay.common.logging;

import java.util.Set;

public final class SensitiveFieldNames {

    private static final Set<String> SENSITIVE_FIELDS = Set.of(
            "password",
            "pin",
            "confirmPin",
            "transactionPin",
            "currentPin",
            "newPin");

    private SensitiveFieldNames() {
    }

    public static boolean isSensitive(String fieldName) {
        return fieldName != null && SENSITIVE_FIELDS.contains(fieldName);
    }
}
