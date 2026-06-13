package com.vaultpay.transaction.retry;

import java.math.BigDecimal;

public record WithdrawalRetryJob(
        Long transactionId,
        String reference,
        String bankCode,
        String accountNumber,
        BigDecimal amount,
        String currency,
        int attemptNumber
) {
    public WithdrawalRetryJob nextAttempt() {
        return new WithdrawalRetryJob(
                transactionId, reference, bankCode, accountNumber, amount, currency, attemptNumber + 1);
    }
}
