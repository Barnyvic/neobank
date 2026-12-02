package com.vaultpay.transaction.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

public record FundWalletRequest(
        @NotNull(message = "Wallet ID is required")
        @Positive(message = "Wallet ID must be positive")
        Long walletId,

        @NotNull(message = "Amount is required")
        @Digits(integer = 15, fraction = 2, message = "Amount must have at most 2 decimal places")
        @DecimalMin(value = "100.00", message = "Minimum funding amount is 100.00")
        BigDecimal amount,

        String idempotencyKey
) {}
