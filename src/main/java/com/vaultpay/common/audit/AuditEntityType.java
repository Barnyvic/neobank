package com.vaultpay.common.audit;

public final class AuditEntityType {

    public static final String HTTP = "HTTP";
    public static final String USER = "USER";
    public static final String AUTH = "AUTH";
    public static final String WALLET = "WALLET";
    public static final String TRANSACTION = "TRANSACTION";
    public static final String FRAUD_ALERT = "FRAUD_ALERT";

    private AuditEntityType() {
    }
}
