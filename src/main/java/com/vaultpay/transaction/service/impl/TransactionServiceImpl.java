package com.vaultpay.transaction.service.impl;

import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.request.TransferRequest;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TransactionServiceImpl implements TransactionService {

    private final TransferService transferService;
    private final FundingService fundingService;
    private final WithdrawalService withdrawalService;
    private final TransactionQueryService transactionQueryService;

    @Override
    public TransactionResponse transfer(Long userId, TransferRequest request) {
        return transferService.transfer(userId, request);
    }

    @Override
    public TransactionResponse initiateFunding(Long userId, FundWalletRequest request) {
        return fundingService.initiateFunding(userId, request);
    }

    @Override
    public TransactionResponse completeFunding(String reference, String paystackReference) {
        return fundingService.completeFunding(reference, paystackReference);
    }

    @Override
    public TransactionResponse completeFunding(String reference, String paystackReference,
                                               java.math.BigDecimal paidAmountMinor, String paidCurrency) {
        return fundingService.completeFunding(reference, paystackReference, paidAmountMinor, paidCurrency);
    }

    @Override
    public TransactionResponse withdraw(Long userId, WithdrawRequest request) {
        return withdrawalService.withdraw(userId, request);
    }

    @Override
    public TransactionResponse completeWithdrawal(String reference) {
        return withdrawalService.completeWithdrawal(reference);
    }

    @Override
    public void failFunding(String reference) {
        fundingService.failFunding(reference);
    }

    @Override
    public TransactionResponse getTransaction(String reference, Long userId) {
        return transactionQueryService.getTransaction(reference, userId);
    }

    @Override
    public Page<TransactionResponse> getTransactionHistory(Long walletId, Long userId, Pageable pageable) {
        return transactionQueryService.getTransactionHistory(walletId, userId, pageable);
    }
}
