package com.vaultpay.transaction.service.impl;

import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.event.WalletFundedEvent;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.fraud.dto.FraudCheckContext;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.paystack.dto.InitializePaymentResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.FundingService;
import com.vaultpay.transaction.support.TransactionConstants;
import com.vaultpay.transaction.support.TransactionSupport;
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
import java.util.Map;
import java.util.Optional;

import static com.vaultpay.common.util.ReferenceGenerator.generate;

@Slf4j
@Service
@RequiredArgsConstructor
public class FundingServiceImpl implements FundingService {

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerService ledgerService;
    private final PaystackService paystackService;
    private final FraudDetectionService fraudDetectionService;
    private final WalletCacheEvictionService walletCacheEvictionService;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditService auditService;
    private final TransactionSupport transactionSupport;

    @Override
    @Transactional
    public TransactionResponse initiateFunding(Long userId, FundWalletRequest request) {
        Optional<Transaction> existing = transactionSupport.findExistingByIdempotencyKey(request.idempotencyKey());
        if (existing.isPresent()) {
            return TransactionResponse.from(existing.get());
        }

        Wallet wallet = walletRepository.findById(request.walletId())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", request.walletId().toString()));
        transactionSupport.validateWalletActive(wallet, "Funding target");
        transactionSupport.validateWalletOwnership(wallet, userId);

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
        LedgerAccount paystackAccount = ledgerService.getOrCreateSystemAccount(TransactionConstants.PAYSTACK_SYSTEM_ACCOUNT);

        JournalEntry journal = ledgerService.createFundingEntry(
                userAccount, paystackAccount, transaction.getAmount(), reference, "Paystack funding: " + paystackReference);

        transaction.setStatus(TransactionStatus.COMPLETED);
        transaction.setJournalEntry(journal);
        transaction.setMetadata(transactionSupport.toJson(Map.of("paystackReference", paystackReference)));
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
}
