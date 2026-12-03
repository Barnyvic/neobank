package com.vaultpay.transaction.service.impl;

import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.InsufficientFundsException;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.fraud.dto.FraudCheckContext;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.retry.WithdrawalRetryJob;
import com.vaultpay.transaction.retry.WithdrawalRetryQueue;
import com.vaultpay.transaction.service.RefundService;
import com.vaultpay.transaction.support.TransactionConstants;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.repository.WalletRepository;
import com.vaultpay.wallet.service.WalletCacheEvictionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static com.vaultpay.common.util.MoneyUtil.hasSufficientFunds;
import java.math.BigDecimal;

import static com.vaultpay.common.util.MoneyUtil.scale;
import static com.vaultpay.common.util.ReferenceGenerator.generate;
import static com.vaultpay.transaction.support.TransactionSupport.maskAccountNumber;

@Service
@RequiredArgsConstructor
public class WithdrawalTransactionWriter {

    public record WithdrawalInitiation(
            Long transactionId,
            String reference,
            String currency,
            String accountHolderName,
            String bankCode,
            String accountNumber,
            java.math.BigDecimal amount,
            Long userId,
            Long walletId,
            String description
    ) {
    }

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerService ledgerService;
    private final FraudDetectionService fraudDetectionService;
    private final WalletCacheEvictionService walletCacheEvictionService;
    private final AuditService auditService;
    private final WithdrawalRetryQueue withdrawalRetryQueue;
    private final RefundService refundService;
    private final TransactionSupport transactionSupport;

    @Transactional(readOnly = true)
    public Optional<TransactionResponse> findExistingResponse(String idempotencyKey) {
        return transactionSupport.findExistingByIdempotencyKey(idempotencyKey)
                .map(TransactionResponse::from);
    }

    @Transactional
    public WithdrawalInitiation debitAndCreateWithdrawal(Long userId, WithdrawRequest request) {
        Wallet wallet = walletRepository.findById(request.walletId())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", request.walletId().toString()));
        transactionSupport.validateWalletActive(wallet, "Withdrawal source");
        transactionSupport.validateWalletOwnership(wallet, userId);

        fraudDetectionService.evaluateOrThrow(FraudCheckContext.forWithdrawal(
                userId, wallet.getId(), request.amount(), wallet.getCurrency().name(),
                request.bankCode(), request.accountNumber()));

        Wallet lockedWallet = walletRepository.findByIdWithLock(wallet.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", wallet.getId().toString()));

        LedgerAccount userAccount = ledgerAccountRepository.findByWalletId(lockedWallet.getId())
                .orElseThrow(() -> new BusinessException(
                        "Ledger account not found for wallet", HttpStatus.INTERNAL_SERVER_ERROR));
        BigDecimal amount = scale(request.amount());
        if (!hasSufficientFunds(userAccount.getBalance(), amount)) {
            throw new InsufficientFundsException();
        }

        LedgerAccount paystackAccount = ledgerService.getOrCreateSystemAccount(TransactionConstants.PAYSTACK_SYSTEM_ACCOUNT);
        LedgerAccount withdrawalSuspense = ledgerService.getOrCreateSystemAccount(TransactionConstants.WITHDRAWAL_SUSPENSE_ACCOUNT);
        String reference = generate("WTH");
        String maskedAccount = maskAccountNumber(request.accountNumber());
        String description = "Withdrawal to bank " + request.bankCode() + " - " + maskedAccount;

        JournalEntry journal = ledgerService.createWithdrawalHoldEntry(
                userAccount, withdrawalSuspense, amount, reference, description);

        Transaction transaction = Transaction.builder()
                .reference(reference)
                .transactionType(TransactionType.WITHDRAWAL)
                .status(TransactionStatus.PENDING_EXTERNAL)
                .amount(amount)
                .currency(lockedWallet.getCurrency().name())
                .description(description)
                .sourceWallet(lockedWallet)
                .journalEntry(journal)
                .idempotencyKey(request.idempotencyKey())
                .metadata(transactionSupport.toJson(Map.of(
                        "bankCode", request.bankCode(),
                        "accountNumber", request.accountNumber())))
                .build();
        transaction = transactionRepository.save(transaction);

        walletCacheEvictionService.evictWalletCaches(lockedWallet.getId(), userId);
        auditService.record(
                AuditEntityType.TRANSACTION,
                transaction.getId(),
                AuditAction.WITHDRAWAL_INITIATED,
                userId,
                Map.of(
                        "reference", reference,
                        "amount", amount.toPlainString(),
                        "bankCode", request.bankCode(),
                        "accountNumber", maskedAccount));

        String accountHolderName = lockedWallet.getUser().getFirstName() + " " + lockedWallet.getUser().getLastName();
        return new WithdrawalInitiation(
                transaction.getId(),
                reference,
                lockedWallet.getCurrency().name(),
                accountHolderName,
                request.bankCode(),
                request.accountNumber(),
                amount,
                userId,
                lockedWallet.getId(),
                description);
    }

    @Transactional
    public void markProcessing(String reference) {
        Transaction transaction = transactionRepository.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));
        transaction.setStatus(TransactionStatus.PROCESSING);
        transactionRepository.save(transaction);

        Long userId = transaction.getSourceWallet() != null && transaction.getSourceWallet().getUser() != null
                ? transaction.getSourceWallet().getUser().getId()
                : null;
        auditService.record(
                AuditEntityType.TRANSACTION,
                transaction.getId(),
                AuditAction.WITHDRAWAL_PROCESSING,
                userId,
                Map.of("reference", reference, "amount", transaction.getAmount().toPlainString()));
    }

    @Transactional
    public void markExternalFailedAndScheduleRetry(WithdrawalInitiation initiation) {
        Transaction transaction = transactionRepository.findByReference(initiation.reference())
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", initiation.reference()));
        transaction.setStatus(TransactionStatus.EXTERNAL_FAILED);
        transactionRepository.save(transaction);

        auditService.record(
                AuditEntityType.TRANSACTION,
                transaction.getId(),
                AuditAction.WITHDRAWAL_EXTERNAL_FAILED,
                initiation.userId(),
                Map.of(
                        "reference", initiation.reference(),
                        "amount", initiation.amount().toPlainString(),
                        "bankCode", initiation.bankCode()));

        withdrawalRetryQueue.schedule(
                new WithdrawalRetryJob(
                        initiation.transactionId(),
                        initiation.reference(),
                        initiation.bankCode(),
                        initiation.accountNumber(),
                        initiation.amount(),
                        initiation.currency(),
                        1),
                Instant.now());
    }

    @Transactional
    public void markFailedAndRefund(String reference) {
        transactionRepository.findByReference(reference).ifPresent(transaction -> {
            transaction.setStatus(TransactionStatus.FAILED);
            transactionRepository.save(transaction);
        });
        refundService.reverseTransaction(reference);
    }

    @Transactional
    public void settleWithdrawal(String reference) {
        Transaction transaction = transactionRepository.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));

        LedgerAccount withdrawalSuspense = ledgerService.getOrCreateSystemAccount(
                TransactionConstants.WITHDRAWAL_SUSPENSE_ACCOUNT);
        LedgerAccount paystackAccount = ledgerService.getOrCreateSystemAccount(
                TransactionConstants.PAYSTACK_SYSTEM_ACCOUNT);

        String settlementRef = reference + "-STL";
        ledgerService.createWithdrawalSettlementEntry(
                withdrawalSuspense,
                paystackAccount,
                transaction.getAmount(),
                settlementRef,
                "Withdrawal settled via Paystack: " + reference);
    }

    /**
     * True when a queued retry should be dropped because the withdrawal is no longer waiting for one
     * (for example the gateway already reported it successful, or it was refunded).
     */
    @Transactional(readOnly = true)
    public boolean isRetryNoLongerNeeded(String reference) {
        return transactionRepository.findByReference(reference)
                .map(transaction -> transaction.getStatus() != TransactionStatus.EXTERNAL_FAILED)
                .orElse(true);
    }

    @Transactional(readOnly = true)
    public TransactionResponse loadResponse(String reference) {
        return transactionRepository.findByReference(reference)
                .map(TransactionResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));
    }
}
