package com.vaultpay.transaction.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.WalletStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class TransactionSupport {

    private final TransactionRepository transactionRepository;
    private final ObjectMapper objectMapper;

    public Optional<Transaction> findExistingByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return transactionRepository.findByIdempotencyKey(idempotencyKey);
    }

    public void validateWalletActive(Wallet wallet, String label) {
        if (wallet.getStatus() == WalletStatus.FROZEN) {
            throw new BusinessException(label + " wallet is frozen", HttpStatus.FORBIDDEN, ErrorCode.WALLET_FROZEN);
        }
        if (wallet.getStatus() == WalletStatus.CLOSED) {
            throw new BusinessException(label + " wallet is closed", HttpStatus.FORBIDDEN, ErrorCode.WALLET_FROZEN);
        }
    }

    public void validateWalletOwnership(Wallet wallet, Long userId) {
        if (!wallet.getUser().getId().equals(userId)) {
            throw new BusinessException("Wallet does not belong to user", HttpStatus.FORBIDDEN, ErrorCode.UNAUTHORIZED);
        }
    }

    public void assertTransactionAccess(Transaction transaction, Long userId) {
        boolean isSource = transaction.getSourceWallet() != null
                && transaction.getSourceWallet().getUser().getId().equals(userId);
        boolean isDest = transaction.getDestWallet() != null
                && transaction.getDestWallet().getUser().getId().equals(userId);
        if (!isSource && !isDest) {
            throw new BusinessException("Transaction does not belong to user", HttpStatus.FORBIDDEN, ErrorCode.UNAUTHORIZED);
        }
    }

    public static String maskAccountNumber(String accountNumber) {
        if (accountNumber == null || accountNumber.length() <= 4) {
            return "****";
        }
        return "*".repeat(accountNumber.length() - 4) + accountNumber.substring(accountNumber.length() - 4);
    }

    public String toJson(Map<String, String> data) {
        try {
            return objectMapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new BusinessException("Failed to serialize metadata", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
}
