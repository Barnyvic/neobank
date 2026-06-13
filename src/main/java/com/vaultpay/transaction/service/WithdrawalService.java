package com.vaultpay.transaction.service;

import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;

public interface WithdrawalService {

    TransactionResponse withdraw(Long userId, WithdrawRequest request);

    TransactionResponse completeWithdrawal(String reference);
}
