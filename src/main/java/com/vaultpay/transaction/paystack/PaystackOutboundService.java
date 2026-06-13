package com.vaultpay.transaction.paystack;

import com.vaultpay.paystack.dto.InitializePaymentResponse;
import com.vaultpay.paystack.dto.TransferRecipientResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.service.impl.FundingTransactionWriter.PendingFunding;
import com.vaultpay.transaction.service.impl.WithdrawalTransactionWriter.WithdrawalInitiation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class PaystackOutboundService {

    private final PaystackService paystackService;

    public String initializeFunding(PendingFunding pending) {
        InitializePaymentResponse paymentResponse = paystackService.initializePayment(
                pending.payerEmail(),
                pending.amountInKobo(),
                pending.transaction().getReference(),
                pending.currency());
        return paymentResponse.getData() != null ? paymentResponse.getData().getAuthorizationUrl() : null;
    }

    public void initiateWithdrawalTransfer(WithdrawalInitiation initiation) {
        TransferRecipientResponse recipientResponse = paystackService.createTransferRecipient(
                initiation.bankCode(),
                initiation.accountNumber(),
                initiation.accountHolderName());

        BigDecimal amountInKobo = initiation.amount().multiply(BigDecimal.valueOf(100));
        paystackService.initiateTransfer(
                recipientResponse.getData().getRecipientCode(),
                amountInKobo,
                initiation.reference(),
                initiation.description(),
                initiation.currency());
    }

    public void initiateWithdrawalRetry(
            String bankCode,
            String accountNumber,
            BigDecimal amount,
            String reference,
            String currency,
            int attemptNumber) {
        TransferRecipientResponse recipientResponse = paystackService.createTransferRecipient(
                bankCode, accountNumber, "VaultPay User");

        BigDecimal amountInKobo = amount.multiply(BigDecimal.valueOf(100));
        paystackService.initiateTransfer(
                recipientResponse.getData().getRecipientCode(),
                amountInKobo,
                reference,
                "Withdrawal retry #" + attemptNumber,
                currency);
    }
}
