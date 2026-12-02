package com.vaultpay.transaction.service.impl;

import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.event.WalletFundedEvent;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.paystack.PaystackOutboundService;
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

@Slf4j
@Service
@RequiredArgsConstructor
public class FundingServiceImpl implements FundingService {

    private final TransactionRepository transactionRepository;
    private final WalletRepository walletRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerService ledgerService;
    private final PaystackOutboundService paystackOutboundService;
    private final FundingTransactionWriter fundingTransactionWriter;
    private final WalletCacheEvictionService walletCacheEvictionService;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditService auditService;
    private final TransactionSupport transactionSupport;

    @Override
    public TransactionResponse initiateFunding(Long userId, FundWalletRequest request) {
        Optional<TransactionResponse> existing = fundingTransactionWriter.findExistingResponse(request.idempotencyKey());
        if (existing.isPresent()) {
            return existing.get();
        }

        FundingTransactionWriter.PendingFunding pending =
                fundingTransactionWriter.createPendingFunding(userId, request);

        try {
            String authUrl = paystackOutboundService.initializeFunding(pending);
            log.info("Funding initiated: ref={}, amount={}, wallet={}",
                    pending.transaction().getReference(),
                    pending.transaction().getAmount(),
                    pending.transaction().getDestWallet().getWalletNumber());
            return TransactionResponse.from(pending.transaction(), authUrl);
        } catch (Exception e) {
            log.error("Paystack initialize failed for ref={}: {}", pending.transaction().getReference(), e.getMessage());
            fundingTransactionWriter.markFundingFailed(pending.transaction().getReference(), userId);
            throw new BusinessException(
                    "Unable to initialize payment with Paystack. Please try again.",
                    HttpStatus.BAD_GATEWAY,
                    ErrorCode.EXTERNAL_SERVICE_FAILURE);
        }
    }

    @Override
    public TransactionResponse completeFunding(String reference, String paystackReference) {
        return completeFunding(reference, paystackReference, null, null);
    }

    @Override
    @Transactional
    public TransactionResponse completeFunding(String reference, String paystackReference,
                                               BigDecimal paidAmountMinor, String paidCurrency) {
        Transaction transaction = transactionRepository.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));

        if (transaction.getStatus() == TransactionStatus.COMPLETED) {
            return TransactionResponse.from(transaction);
        }

        verifyPaidAmount(transaction, paidAmountMinor, paidCurrency);

        Wallet wallet = walletRepository.findByIdWithLock(transaction.getDestWallet().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", transaction.getDestWallet().getId().toString()));

        LedgerAccount userAccount = ledgerAccountRepository.findByWalletId(wallet.getId())
                .orElseThrow(() -> new BusinessException("Ledger account not found for wallet", HttpStatus.INTERNAL_SERVER_ERROR));
        LedgerAccount paystackAccount = ledgerService.getOrCreateSystemAccount(TransactionConstants.PAYSTACK_SYSTEM_ACCOUNT);
        LedgerAccount fundingSuspense = ledgerService.getOrCreateSystemAccount(TransactionConstants.FUNDING_SUSPENSE_ACCOUNT);

        String receiveRef = reference + "-RCV";
        String releaseRef = reference + "-REL";
        ledgerService.createFundingReceiveEntry(
                paystackAccount, fundingSuspense, transaction.getAmount(), receiveRef,
                "Paystack funding received: " + paystackReference);
        JournalEntry journal = ledgerService.createFundingReleaseEntry(
                fundingSuspense, userAccount, transaction.getAmount(), releaseRef,
                "Paystack funding released: " + paystackReference);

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

    private void verifyPaidAmount(Transaction transaction, BigDecimal paidAmountMinor, String paidCurrency) {
        if (paidAmountMinor == null && paidCurrency == null) {
            return;
        }
        BigDecimal expectedMinor = transaction.getAmount().multiply(BigDecimal.valueOf(100));
        boolean amountMatches = paidAmountMinor != null && paidAmountMinor.compareTo(expectedMinor) == 0;
        boolean currencyMatches = paidCurrency != null && paidCurrency.equalsIgnoreCase(transaction.getCurrency());
        if (!amountMatches || !currencyMatches) {
            log.error("Funding amount mismatch, not crediting: ref={}, expected={} {}, gateway reported={} {}",
                    transaction.getReference(), expectedMinor.toPlainString(), transaction.getCurrency(),
                    paidAmountMinor, paidCurrency);
            throw new BusinessException(
                    "Gateway amount does not match the funding request",
                    HttpStatus.CONFLICT, ErrorCode.CONFLICT);
        }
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

        Long userId = transaction.getDestWallet() != null && transaction.getDestWallet().getUser() != null
                ? transaction.getDestWallet().getUser().getId()
                : null;
        auditService.record(
                AuditEntityType.TRANSACTION,
                transaction.getId(),
                AuditAction.FUNDING_FAILED,
                userId,
                Map.of("reference", reference, "amount", transaction.getAmount().toPlainString()));
        log.info("Funding marked as failed: ref={}", reference);
    }
}
