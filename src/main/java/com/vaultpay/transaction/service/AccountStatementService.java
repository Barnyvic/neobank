package com.vaultpay.transaction.service;

import com.vaultpay.transaction.dto.response.AccountStatementResponse;
import com.vaultpay.transaction.enums.StatementExportFormat;

import java.time.LocalDateTime;

public interface AccountStatementService {

    AccountStatementResponse generateStatement(Long walletId, Long userId, LocalDateTime from, LocalDateTime to);

    byte[] exportStatement(Long walletId, Long userId, LocalDateTime from, LocalDateTime to, StatementExportFormat format);
}
