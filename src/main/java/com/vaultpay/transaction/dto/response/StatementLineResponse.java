package com.vaultpay.transaction.dto.response;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record StatementLineResponse(
        LocalDateTime date,
        String reference,
        String transactionType,
        String status,
        String description,
        BigDecimal debit,
        BigDecimal credit,
        BigDecimal balance) {
}
