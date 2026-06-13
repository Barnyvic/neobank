package com.vaultpay.common.audit;

public final class AuditAction {

    public static final String HTTP_REQUEST = "HTTP_REQUEST";
    public static final String REGISTER = "REGISTER";
    public static final String LOGIN_SUCCESS = "LOGIN_SUCCESS";
    public static final String LOGIN_FAILED = "LOGIN_FAILED";
    public static final String LOGOUT = "LOGOUT";
    public static final String PROFILE_UPDATED = "PROFILE_UPDATED";
    public static final String TRANSACTION_PIN_SET = "TRANSACTION_PIN_SET";
    public static final String ACCOUNT_SUSPENDED_PIN_ABUSE = "ACCOUNT_SUSPENDED_PIN_ABUSE";
    public static final String ACCOUNT_CLOSED = "ACCOUNT_CLOSED";
    public static final String WALLET_CREATED = "WALLET_CREATED";
    public static final String WALLET_FROZEN = "WALLET_FROZEN";
    public static final String WALLET_UNFROZEN = "WALLET_UNFROZEN";
    public static final String TRANSFER = "TRANSFER";
    public static final String FUNDING_INITIATED = "FUNDING_INITIATED";
    public static final String FUNDING_FAILED = "FUNDING_FAILED";
    public static final String FUNDING_COMPLETED = "FUNDING_COMPLETED";
    public static final String WITHDRAWAL_INITIATED = "WITHDRAWAL_INITIATED";
    public static final String WITHDRAWAL_PROCESSING = "WITHDRAWAL_PROCESSING";
    public static final String WITHDRAWAL_EXTERNAL_FAILED = "WITHDRAWAL_EXTERNAL_FAILED";
    public static final String WITHDRAWAL_COMPLETED = "WITHDRAWAL_COMPLETED";
    public static final String TRANSACTION_REVERSED = "TRANSACTION_REVERSED";
    public static final String FRAUD_ALERT_RESOLVED = "FRAUD_ALERT_RESOLVED";

    private AuditAction() {
    }
}
