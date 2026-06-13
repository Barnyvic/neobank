package com.vaultpay.transaction.service;

import com.vaultpay.transaction.dto.response.TransactionResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface TransactionQueryService {

    TransactionResponse getTransaction(String reference, Long userId);

    Page<TransactionResponse> getTransactionHistory(Long walletId, Long userId, Pageable pageable);
}
