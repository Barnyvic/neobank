package com.vaultpay.transaction.service.impl;

import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.event.TransactionCompletedEvent;
import com.vaultpay.common.exception.*;
import com.vaultpay.fraud.dto.FraudCheckContext;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.paystack.dto.InitiateTransferResponse;
import com.vaultpay.paystack.dto.TransferRecipientResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.retry.WithdrawalRetryJob;
import com.vaultpay.transaction.retry.WithdrawalRetryQueue;
import com.vaultpay.transaction.service.TransactionLockService;
import com.vaultpay.transaction.service.WithdrawalService;
import com.vaultpay.transaction.support.TransactionConstants;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.user.service.UserService;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.repository.WalletRepository;
import com.vaultpay.wallet.service.WalletCacheEvictionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.vaultpay.common.util.MoneyUtil.hasSufficientFunds;
import static com.vaultpay.common.util.ReferenceGenerator.generate;
import static com.vaultpay.transaction.support.TransactionSupport.maskAccountNumber;

@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalServiceImpl implements WithdrawalService {

    private static final Set<TransactionStatus> COMPLETABLE_WITHDRAWAL_STATUSES =
            Set.of(TransactionStatus.PROCESSING, TransactionStatus.PENDING_EXTERNAL);

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerService ledgerService;
    private final UserService userService;
    private final PaystackService paystackService;
    private final FraudDetectionService fraudDetectionService;
    private final TransactionLockService lockService;
    private final WalletCacheEvictionService walletCacheEvictionService;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditService auditService;
    private final WithdrawalRetryQueue withdrawalRetryQueue;
    private final TransactionSupport transactionSupport;

    @Override
    @Transactional
    public TransactionResponse withdraw(Long userId, WithdrawRequest request) {
        Optional<Transaction> existing = transactionSupport.findExistingByIdempotencyKey(request.idempotencyKey());
        if (existing.isPresent()) {
            return TransactionResponse.from(existing.get());
        }

        if (!userService.verifyTransactionPin(userId, request.transactionPin())) {
            throw new BusinessException("Invalid transaction PIN", HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        }

        Wallet wallet = walletRepository.findById(request.walletId())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", request.walletId().toString()));
        transactionSupport.validateWalletActive(wallet, "Withdrawal source");
        transactionSupport.validateWalletOwnership(wallet, userId);

        fraudDetectionService.evaluateOrThrow(FraudCheckContext.forWithdrawal(
                userId, wallet.getId(), request.amount(), wallet.getCurrency().name(),
                request.bankCode(), request.accountNumber()));

        if (!lockService.acquireLock(userId, wallet.getId())) {
            throw new BusinessException(
                    "A transaction is already in progress for this wallet. Please wait.",
                    HttpStatus.CONFLICT, ErrorCode.TRANSACTION_IN_PROGRESS);
        }

        try {
            Wallet lockedWallet = walletRepository.findByIdWithLock(wallet.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Wallet", wallet.getId().toString()));

            LedgerAccount userAccount = ledgerAccountRepository.findByWalletId(lockedWallet.getId())
                    .orElseThrow(() -> new BusinessException("Ledger account not found for wallet", HttpStatus.INTERNAL_SERVER_ERROR));

            if (!hasSufficientFunds(userAccount.getBalance(), request.amount())) {
                throw new InsufficientFundsException();
            }
            LedgerAccount paystackAccount = ledgerService.getOrCreateSystemAccount(TransactionConstants.PAYSTACK_SYSTEM_ACCOUNT);

            String reference = generate("WTH");
            String maskedAccount = maskAccountNumber(request.accountNumber());
            String description = "Withdrawal to bank " + request.bankCode() + " - " + maskedAccount;

            JournalEntry journal = ledgerService.createWithdrawalEntry(
                    userAccount, paystackAccount, request.amount(), reference, description);

            Transaction transaction = Transaction.builder()
                    .reference(reference)
                    .transactionType(TransactionType.WITHDRAWAL)
                    .status(TransactionStatus.PENDING_EXTERNAL)
                    .amount(request.amount())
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
                            "amount", request.amount().toPlainString(),
                            "bankCode", request.bankCode(),
                            "accountNumber", maskedAccount));

            try {
                TransferRecipientResponse recipientResponse = paystackService.createTransferRecipient(
                        request.bankCode(), request.accountNumber(),
                        lockedWallet.getUser().getFirstName() + " " + lockedWallet.getUser().getLastName());

                BigDecimal amountInKobo = request.amount().multiply(BigDecimal.valueOf(100));
                paystackService.initiateTransfer(
                        recipientResponse.getData().getRecipientCode(),
                        amountInKobo, reference, description, lockedWallet.getCurrency().name());

                transaction.setStatus(TransactionStatus.PROCESSING);
                transactionRepository.save(transaction);
                log.info("Withdrawal initiated: ref={}, amount={}, wallet={}", reference, request.amount(), lockedWallet.getWalletNumber());
            } catch (Exception e) {
                log.error("Paystack transfer failed for ref={}: {}", reference, e.getMessage());
                transaction.setStatus(TransactionStatus.EXTERNAL_FAILED);
                transactionRepository.save(transaction);

                withdrawalRetryQueue.schedule(
                        new WithdrawalRetryJob(
                                transaction.getId(),
                                reference,
                                request.bankCode(),
                                request.accountNumber(),
                                request.amount(),
                                lockedWallet.getCurrency().name(),
                                1),
                        Instant.now());
            }

            return TransactionResponse.from(transaction);
        } finally {
            lockService.releaseLock(userId, wallet.getId());
        }
    }

    @Override
    @Transactional
    public TransactionResponse completeWithdrawal(String reference) {
        Transaction transaction = transactionRepository.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));

        if (transaction.getStatus() == TransactionStatus.COMPLETED) {
            return TransactionResponse.from(transaction);
        }

        if (!COMPLETABLE_WITHDRAWAL_STATUSES.contains(transaction.getStatus())) {
            log.warn("Ignoring transfer.success for unexpected status: ref={}, status={}", reference, transaction.getStatus());
            return TransactionResponse.from(transaction);
        }

        transaction.setStatus(TransactionStatus.COMPLETED);
        transactionRepository.save(transaction);

        Long userId = transaction.getSourceWallet() != null && transaction.getSourceWallet().getUser() != null
                ? transaction.getSourceWallet().getUser().getId()
                : null;
        auditService.record(
                AuditEntityType.TRANSACTION,
                transaction.getId(),
                AuditAction.WITHDRAWAL_COMPLETED,
                userId,
                Map.of("reference", reference, "amount", transaction.getAmount().toPlainString()));

        eventPublisher.publishEvent(new TransactionCompletedEvent(this, transaction.getId(), reference));
        log.info("Withdrawal completed via webhook: ref={}", reference);

        return TransactionResponse.from(transaction);
    }
}
