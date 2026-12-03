package com.vaultpay.transaction.service;

import java.math.BigDecimal;

public interface TransactionThrottleService {

    boolean checkAndMark(Long userId, BigDecimal amount, String destWalletNumber);

    /** Clears the mark after a failed attempt so the user can retry straight away. */
    void release(Long userId, BigDecimal amount, String destWalletNumber);
}
