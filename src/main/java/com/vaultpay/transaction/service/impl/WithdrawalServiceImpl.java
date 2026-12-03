package com.vaultpay.transaction.service.impl;

import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.event.TransactionCompletedEvent;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.paystack.PaystackOutboundService;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.TransactionLockService;
import com.vaultpay.transaction.service.WithdrawalService;
import com.vaultpay.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalServiceImpl implements WithdrawalService {

    // EXTERNAL_FAILED is completable on purpose: when the gateway call timed out but the payout went
    // through, our retry would be rejected as a duplicate reference and we would auto-refund a
    // withdrawal that was in fact paid. transfer.success must win over that local guess.
    private static final Set<TransactionStatus> COMPLETABLE_WITHDRAWAL_STATUSES =
            Set.of(TransactionStatus.PROCESSING, TransactionStatus.PENDING_EXTERNAL, TransactionStatus.EXTERNAL_FAILED);

    private final TransactionRepository transactionRepository;
    private final UserService userService;
    private final TransactionLockService lockService;
    private final PaystackOutboundService paystackOutboundService;
    private final WithdrawalTransactionWriter withdrawalTransactionWriter;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditService auditService;

    @Override
    public TransactionResponse withdraw(Long userId, WithdrawRequest request) {
        Optional<TransactionResponse> existing = withdrawalTransactionWriter.findExistingResponse(request.idempotencyKey());
        if (existing.isPresent()) {
            return existing.get();
        }

        if (!userService.verifyTransactionPin(userId, request.transactionPin())) {
            throw new BusinessException("Invalid transaction PIN", HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        }

        if (!lockService.acquireLock(userId, request.walletId())) {
            throw new BusinessException(
                    "A transaction is already in progress for this wallet. Please wait.",
                    HttpStatus.CONFLICT, ErrorCode.TRANSACTION_IN_PROGRESS);
        }

        try {
            WithdrawalTransactionWriter.WithdrawalInitiation initiation =
                    withdrawalTransactionWriter.debitAndCreateWithdrawal(userId, request);

            try {
                paystackOutboundService.initiateWithdrawalTransfer(initiation);
                withdrawalTransactionWriter.markProcessing(initiation.reference());
                log.info("Withdrawal initiated: ref={}, amount={}, wallet={}",
                        initiation.reference(), initiation.amount(), initiation.walletId());
            } catch (Exception e) {
                log.error("Paystack transfer failed for ref={}: {}", initiation.reference(), e.getMessage());
                withdrawalTransactionWriter.markExternalFailedAndScheduleRetry(initiation);
            }

            return withdrawalTransactionWriter.loadResponse(initiation.reference());
        } finally {
            lockService.releaseLock(userId, request.walletId());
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

        withdrawalTransactionWriter.settleWithdrawal(reference);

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
