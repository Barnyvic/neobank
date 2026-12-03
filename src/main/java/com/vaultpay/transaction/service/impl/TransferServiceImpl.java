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
import com.vaultpay.transaction.dto.request.TransferRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.TransactionLockService;
import com.vaultpay.transaction.service.TransactionThrottleService;
import com.vaultpay.transaction.service.TransferService;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.user.service.UserService;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.WalletStatus;
import com.vaultpay.wallet.repository.WalletRepository;
import com.vaultpay.wallet.service.WalletCacheEvictionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import static com.vaultpay.common.util.MoneyUtil.hasSufficientFunds;
import static com.vaultpay.common.util.MoneyUtil.scale;
import static com.vaultpay.common.util.ReferenceGenerator.generate;

@Slf4j
@Service
@RequiredArgsConstructor
public class TransferServiceImpl implements TransferService {

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerService ledgerService;
    private final UserService userService;
    private final TransactionThrottleService throttleService;
    private final FraudDetectionService fraudDetectionService;
    private final TransactionLockService lockService;
    private final WalletCacheEvictionService walletCacheEvictionService;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditService auditService;
    private final TransactionSupport transactionSupport;

    @Override
    @Transactional
    public TransactionResponse transfer(Long userId, TransferRequest request) {
        Optional<Transaction> existing = transactionSupport.findExistingByIdempotencyKey(request.idempotencyKey());
        if (existing.isPresent()) {
            return TransactionResponse.from(existing.get());
        }

        if (!userService.verifyTransactionPin(userId, request.transactionPin())) {
            throw new BusinessException("Invalid transaction PIN", HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        }

        Wallet destWallet = walletRepository.findByWalletNumber(request.recipientWalletNumber())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", request.recipientWalletNumber()));
        transactionSupport.validateWalletActive(destWallet, "Destination");

        // Send from the sender's active wallet in the recipient's currency. Picking "the first active
        // wallet" could move NGN into a USD wallet at 1:1.
        Wallet sourceWallet = walletRepository.findByUserId(userId).stream()
                .filter(w -> w.getStatus() == WalletStatus.ACTIVE)
                .filter(w -> w.getCurrency() == destWallet.getCurrency())
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                        "You have no active " + destWallet.getCurrency() + " wallet to send from",
                        HttpStatus.BAD_REQUEST));

        transactionSupport.validateWalletActive(sourceWallet, "Source");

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
            throttleService.release(userId, request.amount(), request.recipientWalletNumber());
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
        } catch (RuntimeException e) {
            // The transfer did not happen (e.g. insufficient funds): let the user retry immediately
            // instead of waiting out the duplicate-protection window.
            throttleService.release(userId, request.amount(), request.recipientWalletNumber());
            throw e;
        } finally {
            lockService.releaseLock(userId, sourceWallet.getId());
        }
    }
}
