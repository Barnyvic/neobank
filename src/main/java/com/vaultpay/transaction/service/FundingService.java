package com.vaultpay.transaction.service;

import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;

public interface FundingService {

    TransactionResponse initiateFunding(Long userId, FundWalletRequest request);

    TransactionResponse completeFunding(String reference, String paystackReference);

    /**
     * Completes funding after verifying the amount and currency the gateway reports (amount in the
     * currency's minor unit, e.g. kobo) against what was initialised. A mismatch is never credited.
     */
    TransactionResponse completeFunding(String reference, String paystackReference,
                                        java.math.BigDecimal paidAmountMinor, String paidCurrency);

    void failFunding(String reference);
}
