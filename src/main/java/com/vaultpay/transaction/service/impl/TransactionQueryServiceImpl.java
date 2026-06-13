package com.vaultpay.transaction.service.impl;

import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.TransactionQueryService;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TransactionQueryServiceImpl implements TransactionQueryService {

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final TransactionSupport transactionSupport;

    @Override
    @Transactional(readOnly = true)
    public TransactionResponse getTransaction(String reference, Long userId) {
        Transaction transaction = transactionRepository.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));
        transactionSupport.assertTransactionAccess(transaction, userId);
        return TransactionResponse.from(transaction);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TransactionResponse> getTransactionHistory(Long walletId, Long userId, Pageable pageable) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", walletId.toString()));
        transactionSupport.validateWalletOwnership(wallet, userId);
        return transactionRepository
                .findBySourceWalletIdOrDestWalletIdOrderByCreatedAtDesc(walletId, walletId, pageable)
                .map(TransactionResponse::from);
    }
}
