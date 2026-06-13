package com.vaultpay.transaction.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.event.TransactionCompletedEvent;
import com.vaultpay.common.event.WalletFundedEvent;
import com.vaultpay.common.exception.*;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.paystack.dto.InitializePaymentResponse;
import com.vaultpay.paystack.dto.InitiateTransferResponse;
import com.vaultpay.paystack.dto.TransferRecipientResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.request.TransferRequest;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.fraud.dto.FraudCheckContext;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.transaction.service.TransactionLockService;
import com.vaultpay.transaction.service.TransactionService;
import com.vaultpay.transaction.service.TransactionThrottleService;
import com.vaultpay.transaction.retry.WithdrawalRetryJob;
import com.vaultpay.transaction.retry.WithdrawalRetryQueue;
import com.vaultpay.user.service.UserService;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.WalletStatus;
import com.vaultpay.wallet.repository.WalletRepository;
import com.vaultpay.wallet.service.WalletCacheEvictionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.vaultpay.common.config.CacheConfig.*;
import static com.vaultpay.common.util.MoneyUtil.*;
import static com.vaultpay.common.util.ReferenceGenerator.generate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class TransactionServiceImpl implements TransactionService {

    private static final String PAYSTACK_SYSTEM_ACCOUNT = "PAYSTACK_LIABILITY";

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerService ledgerService;
    private final UserService userService;
    private final PaystackService paystackService;
    private final TransactionThrottleService throttleService;
    private final FraudDetectionService fraudDetectionService;
    private final TransactionLockService lockService;
    private final WalletCacheEvictionService walletCacheEvictionService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final WithdrawalRetryQueue withdrawalRetryQueue;

    @Override
    @Transactional
    public TransactionResponse transfer(Long userId, TransferRequest request) {
        Optional<Transaction> existing = findExistingByIdempotencyKey(request.idempotencyKey());
        if (existing.isPresent()) {
            return TransactionResponse.from(existing.get());
        }

        if (!userService.verifyTransactionPin(userId, request.transactionPin())) {
            throw new BusinessException("Invalid transaction PIN", HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        }

        Wallet sourceWallet = walletRepository.findByUserId(userId).stream()
                .filter(w -> w.getStatus() == WalletStatus.ACTIVE)
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Active wallet", userId.toString()));

        validateWalletActive(sourceWallet, "Source");

        Wallet destWallet = walletRepository.findByWalletNumber(request.recipientWalletNumber())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", request.recipientWalletNumber()));
        validateWalletActive(destWallet, "Destination");

        if (sourceWallet.getId().equals(destWallet.getId())) {
            throw new BusinessException("Cannot transfer to the same wallet", HttpStatus.BAD_REQUEST);
        }

        fraudDetectionService.evaluateOrThrow(FraudCheckContext.forTransfer(
                userId, request.amount(), sourceWallet.getCurrency().name(), request.recipientWalletNumber()));

        if (!throttleService.checkAndMark(userId, request.amount(), request.recipientWalletNumber())) {
            throw new BusinessException(
                    "Duplicate transaction detected. Please wait 30 seconds before retrying the same transfer.",
                    HttpStatus.TOO_MANY_REQUESTS, ErrorCode.DUPLICATE_TRANSACTION);
        }

        if (!lockService.acquireLock(userId, sourceWallet.getId())) {
            throw new BusinessException(
                    "A transaction is already in progress for this wallet. Please wait.",
                    HttpStatus.CONFLICT, ErrorCode.TRANSACTION_IN_PROGRESS);
        }

        try {
            Wallet lockedSource = walletRepository.findByIdWithLock(sourceWallet.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Wallet", sourceWallet.getId().toString()));

            LedgerAccount sourceAccount = ledgerAccountRepository.findByWalletId(lockedSource.getId())
                    .orElseThrow(() -> new BusinessException("Ledger account not found for source wallet", HttpStatus.INTERNAL_SERVER_ERROR));
            LedgerAccount destAccount = ledgerAccountRepository.findByWalletId(destWallet.getId())
                    .orElseThrow(() -> new BusinessException("Ledger account not found for destination wallet", HttpStatus.INTERNAL_SERVER_ERROR));

            if (!hasSufficientFunds(sourceAccount.getBalance(), request.amount())) {
                throw new InsufficientFundsException();
            }

            String reference = generate("TRF");
            String description = request.description() != null ? request.description() : "Transfer to " + destWallet.getWalletNumber();

            BigDecimal scaledAmount = scale(request.amount());

            JournalEntry journal = ledgerService.createTransferEntry(sourceAccount, destAccount, scaledAmount, reference, description);

            Transaction transaction = Transaction.builder()
                    .reference(reference)
                    .transactionType(TransactionType.TRANSFER)
                    .status(TransactionStatus.COMPLETED)
                    .amount(scaledAmount)
                    .currency(lockedSource.getCurrency().name())
                    .description(description)
                    .sourceWallet(lockedSource)
                    .destWallet(destWallet)
                    .journalEntry(journal)
                    .idempotencyKey(request.idempotencyKey())
                    .build();
            transaction = transactionRepository.save(transaction);

            walletCacheEvictionService.evictWalletCaches(lockedSource.getId(), userId);
            walletCacheEvictionService.evictWalletCaches(destWallet.getId(), destWallet.getUser().getId());

            eventPublisher.publishEvent(new TransactionCompletedEvent(this, transaction.getId(), reference));
            auditService.record(
                    AuditEntityType.TRANSACTION,
                    transaction.getId(),
                    AuditAction.TRANSFER,
                    userId,
                    Map.of(
                            "reference", reference,
                            "amount", scaledAmount.toPlainString(),
                            "sourceWallet", lockedSource.getWalletNumber(),
                            "destWallet", destWallet.getWalletNumber()));
            log.info("Transfer completed: ref={}, amount={}, {} -> {}", reference, request.amount(),
                    lockedSource.getWalletNumber(), destWallet.getWalletNumber());

            return TransactionResponse.from(transaction);
        } finally {
            lockService.releaseLock(userId, sourceWallet.getId());
        }
    }

    @Override
    @Transactional
    public TransactionResponse initiateFunding(Long userId, FundWalletRequest request) {
        Optional<Transaction> existing = findExistingByIdempotencyKey(request.idempotencyKey());
        if (existing.isPresent()) {
            return TransactionResponse.from(existing.get());
        }

        Wallet wallet = walletRepository.findById(request.walletId())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", request.walletId().toString()));
        validateWalletActive(wallet, "Funding target");
        validateWalletOwnership(wallet, userId);

        fraudDetectionService.evaluateOrThrow(FraudCheckContext.forDeposit(
                userId, wallet.getId(), request.amount(), wallet.getCurrency().name()));

        String reference = generate("FND");

        Transaction transaction = Transaction.builder()
                .reference(reference)
                .transactionType(TransactionType.DEPOSIT)
                .status(TransactionStatus.PENDING)
                .amount(request.amount())
                .currency(wallet.getCurrency().name())
                .description("Wallet funding via Paystack")
                .destWallet(wallet)
                .idempotencyKey(request.idempotencyKey())
                .build();
        transaction = transactionRepository.save(transaction);

        String email = wallet.getUser().getEmail();
        BigDecimal amountInKobo = request.amount().multiply(BigDecimal.valueOf(100));
        InitializePaymentResponse paymentResponse = paystackService.initializePayment(
                email, amountInKobo, reference, wallet.getCurrency().name());

        String authUrl = paymentResponse.getData() != null ? paymentResponse.getData().getAuthorizationUrl() : null;

        auditService.record(
                AuditEntityType.TRANSACTION,
                transaction.getId(),
                AuditAction.FUNDING_INITIATED,
                userId,
                Map.of(
                        "reference", reference,
                        "amount", request.amount().toPlainString(),
                        "walletId", wallet.getId()));
        log.info("Funding initiated: ref={}, amount={}, wallet={}", reference, request.amount(), wallet.getWalletNumber());
        return TransactionResponse.from(transaction, authUrl);
    }

    @Override
    @Transactional
    public TransactionResponse completeFunding(String reference, String paystackReference) {
        Transaction transaction = transactionRepository.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));

        if (transaction.getStatus() == TransactionStatus.COMPLETED) {
            return TransactionResponse.from(transaction);
        }

        Wallet wallet = walletRepository.findByIdWithLock(transaction.getDestWallet().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", transaction.getDestWallet().getId().toString()));

        LedgerAccount userAccount = ledgerAccountRepository.findByWalletId(wallet.getId())
                .orElseThrow(() -> new BusinessException("Ledger account not found for wallet", HttpStatus.INTERNAL_SERVER_ERROR));
        LedgerAccount paystackAccount = ledgerService.getOrCreateSystemAccount(PAYSTACK_SYSTEM_ACCOUNT);

        JournalEntry journal = ledgerService.createFundingEntry(
                userAccount, paystackAccount, transaction.getAmount(), reference, "Paystack funding: " + paystackReference);

        transaction.setStatus(TransactionStatus.COMPLETED);
        transaction.setJournalEntry(journal);
        transaction.setMetadata(toJson(Map.of("paystackReference", paystackReference)));
        transactionRepository.save(transaction);

        walletCacheEvictionService.evictWalletCaches(wallet.getId(), wallet.getUser().getId());

        auditService.record(
                AuditEntityType.TRANSACTION,
                transaction.getId(),
                AuditAction.FUNDING_COMPLETED,
                wallet.getUser().getId(),
                Map.of(
                        "reference", reference,
                        "paystackReference", paystackReference,
                        "amount", transaction.getAmount().toPlainString()));
        eventPublisher.publishEvent(new WalletFundedEvent(this, wallet.getId(), transaction.getAmount(), reference));
        log.info("Funding completed: ref={}, amount={}, wallet={}", reference, transaction.getAmount(), wallet.getWalletNumber());

        return TransactionResponse.from(transaction);
    }

    @Override
    @Transactional
    public TransactionResponse withdraw(Long userId, WithdrawRequest request) {
        Optional<Transaction> existing = findExistingByIdempotencyKey(request.idempotencyKey());
        if (existing.isPresent()) {
            return TransactionResponse.from(existing.get());
        }

        if (!userService.verifyTransactionPin(userId, request.transactionPin())) {
            throw new BusinessException("Invalid transaction PIN", HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        }

        Wallet wallet = walletRepository.findById(request.walletId())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", request.walletId().toString()));
        validateWalletActive(wallet, "Withdrawal source");
        validateWalletOwnership(wallet, userId);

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
            LedgerAccount paystackAccount = ledgerService.getOrCreateSystemAccount(PAYSTACK_SYSTEM_ACCOUNT);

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
                    .metadata(toJson(Map.of("bankCode", request.bankCode(), "accountNumber", request.accountNumber())))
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
                InitiateTransferResponse transferResponse = paystackService.initiateTransfer(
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

    private static final Set<TransactionStatus> COMPLETABLE_WITHDRAWAL_STATUSES =
            Set.of(TransactionStatus.PROCESSING, TransactionStatus.PENDING_EXTERNAL);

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

    @Override
    @Transactional
    public void failFunding(String reference) {
        Transaction transaction = transactionRepository.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));

        if (transaction.getStatus() != TransactionStatus.PENDING) {
            log.warn("Ignoring charge.failed for non-PENDING transaction: ref={}, status={}", reference, transaction.getStatus());
            return;
        }

        transaction.setStatus(TransactionStatus.FAILED);
        transactionRepository.save(transaction);
        log.info("Funding marked as failed: ref={}", reference);
    }

    @Override
    @Transactional(readOnly = true)
    public TransactionResponse getTransaction(String reference, Long userId) {
        Transaction transaction = transactionRepository.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));
        assertTransactionAccess(transaction, userId);
        return TransactionResponse.from(transaction);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TransactionResponse> getTransactionHistory(Long walletId, Long userId, Pageable pageable) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", walletId.toString()));
        validateWalletOwnership(wallet, userId);
        return transactionRepository
                .findBySourceWalletIdOrDestWalletIdOrderByCreatedAtDesc(walletId, walletId, pageable)
                .map(TransactionResponse::from);
    }

    private Optional<Transaction> findExistingByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return transactionRepository.findByIdempotencyKey(idempotencyKey);
    }

    private void validateWalletActive(Wallet wallet, String label) {
        if (wallet.getStatus() == WalletStatus.FROZEN) {
            throw new BusinessException(label + " wallet is frozen", HttpStatus.FORBIDDEN, ErrorCode.WALLET_FROZEN);
        }
        if (wallet.getStatus() == WalletStatus.CLOSED) {
            throw new BusinessException(label + " wallet is closed", HttpStatus.FORBIDDEN, ErrorCode.WALLET_FROZEN);
        }
    }

    private void assertTransactionAccess(Transaction transaction, Long userId) {
        boolean isSource = transaction.getSourceWallet() != null
                && transaction.getSourceWallet().getUser().getId().equals(userId);
        boolean isDest = transaction.getDestWallet() != null
                && transaction.getDestWallet().getUser().getId().equals(userId);
        if (!isSource && !isDest) {
            throw new BusinessException("Transaction does not belong to user", HttpStatus.FORBIDDEN, ErrorCode.UNAUTHORIZED);
        }
    }

    private void validateWalletOwnership(Wallet wallet, Long userId) {
        if (!wallet.getUser().getId().equals(userId)) {
            throw new BusinessException("Wallet does not belong to user", HttpStatus.FORBIDDEN, ErrorCode.UNAUTHORIZED);
        }
    }

    private static String maskAccountNumber(String accountNumber) {
        if (accountNumber == null || accountNumber.length() <= 4) {
            return "****";
        }
        return "*".repeat(accountNumber.length() - 4) + accountNumber.substring(accountNumber.length() - 4);
    }

    private String toJson(Map<String, String> data) {
        try {
            return objectMapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new BusinessException("Failed to serialize metadata", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
}
