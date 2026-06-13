package com.vaultpay.transaction.dto.response;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record AccountStatementResponse(
        String accountHolderName,
        String walletNumber,
        String currency,
        LocalDateTime periodStart,
        LocalDateTime periodEnd,
        BigDecimal openingBalance,
        BigDecimal closingBalance,
        List<StatementLineResponse> lines) {
}
