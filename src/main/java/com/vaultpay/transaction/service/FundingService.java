package com.vaultpay.transaction.service;

import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;

public interface FundingService {

    TransactionResponse initiateFunding(Long userId, FundWalletRequest request);

    TransactionResponse completeFunding(String reference, String paystackReference);

    void failFunding(String reference);
}
