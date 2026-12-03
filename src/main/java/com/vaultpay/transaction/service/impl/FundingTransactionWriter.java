package com.vaultpay.transaction.service.impl;

import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.fraud.dto.FraudCheckContext;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import static com.vaultpay.common.util.MoneyUtil.scale;
import static com.vaultpay.common.util.ReferenceGenerator.generate;

@Service
@RequiredArgsConstructor
public class FundingTransactionWriter {

    public record PendingFunding(
            Transaction transaction,
            String payerEmail,
            BigDecimal amountInKobo,
            String currency
    ) {
    }

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final FraudDetectionService fraudDetectionService;
    private final AuditService auditService;
    private final TransactionSupport transactionSupport;

    @Transactional(readOnly = true)
    public Optional<TransactionResponse> findExistingResponse(String idempotencyKey) {
        return transactionSupport.findExistingByIdempotencyKey(idempotencyKey)
                .map(TransactionResponse::from);
    }

    @Transactional
    public PendingFunding createPendingFunding(Long userId, FundWalletRequest request) {
        Wallet wallet = walletRepository.findById(request.walletId())
                .orElseThrow(() -> new com.vaultpay.common.exception.ResourceNotFoundException(
                        "Wallet", request.walletId().toString()));
        transactionSupport.validateWalletActive(wallet, "Funding target");
        transactionSupport.validateWalletOwnership(wallet, userId);

        fraudDetectionService.evaluateOrThrow(FraudCheckContext.forDeposit(
                userId, wallet.getId(), request.amount(), wallet.getCurrency().name()));

        BigDecimal amount = scale(request.amount());
        String reference = generate("FND");
        Transaction transaction = Transaction.builder()
                .reference(reference)
                .transactionType(TransactionType.DEPOSIT)
                .status(TransactionStatus.PENDING)
                .amount(amount)
                .currency(wallet.getCurrency().name())
                .description("Wallet funding via Paystack")
                .destWallet(wallet)
                .idempotencyKey(request.idempotencyKey())
                .build();
        transaction = transactionRepository.save(transaction);

        auditService.record(
                AuditEntityType.TRANSACTION,
                transaction.getId(),
                AuditAction.FUNDING_INITIATED,
                userId,
                Map.of(
                        "reference", reference,
                        "amount", amount.toPlainString(),
                        "walletId", wallet.getId()));

        BigDecimal amountInKobo = amount.multiply(BigDecimal.valueOf(100));
        return new PendingFunding(transaction, wallet.getUser().getEmail(), amountInKobo, wallet.getCurrency().name());
    }

    @Transactional
    public void markFundingFailed(String reference, Long userId) {
        transactionRepository.findByReference(reference).ifPresent(transaction -> {
            if (transaction.getStatus() == TransactionStatus.PENDING) {
                transaction.setStatus(TransactionStatus.FAILED);
                transactionRepository.save(transaction);
                auditService.record(
                        AuditEntityType.TRANSACTION,
                        transaction.getId(),
                        AuditAction.FUNDING_FAILED,
                        userId,
                        Map.of(
                                "reference", reference,
                                "amount", transaction.getAmount().toPlainString()));
            }
        });
    }
}
