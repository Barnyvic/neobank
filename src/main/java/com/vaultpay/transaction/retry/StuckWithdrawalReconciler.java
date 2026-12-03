package com.vaultpay.transaction.retry;

import com.vaultpay.paystack.dto.VerifyTransferResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.RefundService;
import com.vaultpay.transaction.service.WithdrawalService;
import com.vaultpay.transaction.service.impl.WithdrawalTransactionWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Safety net for withdrawals that would otherwise hold a customer's money forever.
 *
 * <p>Retries live in a Redis queue and a job is removed from it before it is processed, so a crash
 * mid-retry loses the job; likewise a webhook can simply never arrive. Rather than guess, this asks
 * the gateway what actually happened to each stale withdrawal and applies that answer through the
 * same idempotent paths the webhook uses, so running it alongside webhooks or on several instances
 * is safe.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StuckWithdrawalReconciler {

    public enum Outcome {
        COMPLETED,
        REVERSED,
        REFUNDED_NOT_SENT,
        MARKED_PROCESSING,
        STILL_PENDING
    }

    private static final Set<String> GATEWAY_FAILED = Set.of("failed", "reversed", "rejected", "abandoned", "blocked");
    private static final int RECHECK_CACHE_LIMIT = 10_000;

    private final TransactionRepository transactionRepository;
    private final PaystackService paystackService;
    private final WithdrawalService withdrawalService;
    private final RefundService refundService;
    private final WithdrawalTransactionWriter withdrawalTransactionWriter;
    private final WithdrawalRetryProperties properties;

    /** reference -> when we last asked the gateway, to avoid hammering it for slow payouts. */
    private final Map<String, Instant> lastChecked = new LinkedHashMap<>();

    /** Runs one sweep. Returns how many withdrawals were examined. */
    public int sweep() {
        LocalDateTime now = LocalDateTime.now();
        List<Transaction> stale = new ArrayList<>();
        stale.addAll(transactionRepository.findByTransactionTypeAndStatusInAndUpdatedAtBeforeOrderByUpdatedAtAsc(
                TransactionType.WITHDRAWAL,
                EnumSet.of(TransactionStatus.PENDING_EXTERNAL, TransactionStatus.EXTERNAL_FAILED),
                now.minusMinutes(properties.getStuckAfterMinutes()),
                PageRequest.of(0, properties.getReconcileBatchSize())));
        stale.addAll(transactionRepository.findByTransactionTypeAndStatusInAndUpdatedAtBeforeOrderByUpdatedAtAsc(
                TransactionType.WITHDRAWAL,
                EnumSet.of(TransactionStatus.PROCESSING),
                now.minusMinutes(properties.getProcessingStuckAfterMinutes()),
                PageRequest.of(0, properties.getReconcileBatchSize())));

        int examined = 0;
        for (Transaction transaction : stale) {
            if (!dueForCheck(transaction.getReference())) {
                continue;
            }
            examined++;
            try {
                reconcile(transaction);
            } catch (Exception e) {
                // Gateway unreachable or a transient failure: leave it, the next sweep tries again.
                log.warn("Could not reconcile withdrawal ref={}: {}", transaction.getReference(), e.getMessage());
                forget(transaction.getReference());
            }
        }
        return examined;
    }

    /** Asks the gateway about one withdrawal and applies the answer. */
    public Outcome reconcile(Transaction transaction) {
        String reference = transaction.getReference();
        TransactionStatus localStatus = transaction.getStatus();

        Optional<VerifyTransferResponse> gateway = paystackService.verifyTransfer(reference);

        if (gateway.isEmpty()) {
            if (localStatus == TransactionStatus.PROCESSING) {
                // We believe we sent it but the gateway has no record: do not touch the money blindly.
                log.error("Withdrawal ref={} is PROCESSING but unknown to the gateway; needs manual review", reference);
                return Outcome.STILL_PENDING;
            }
            // The payout was never created, so nothing left our account: give the customer their money back.
            log.warn("Withdrawal ref={} was never created at the gateway (local status {}); refunding", reference, localStatus);
            withdrawalTransactionWriter.markFailedAndRefund(reference);
            return Outcome.REFUNDED_NOT_SENT;
        }

        String gatewayStatus = gateway.get().getData().getStatus().toLowerCase();
        if ("success".equals(gatewayStatus)) {
            log.warn("Withdrawal ref={} succeeded at the gateway but is {} locally; completing", reference, localStatus);
            withdrawalService.completeWithdrawal(reference);
            return Outcome.COMPLETED;
        }
        if (GATEWAY_FAILED.contains(gatewayStatus)) {
            log.warn("Withdrawal ref={} is '{}' at the gateway but {} locally; reversing", reference, gatewayStatus, localStatus);
            refundService.reverseTransaction(reference);
            return Outcome.REVERSED;
        }

        // Still in flight at the gateway (pending / otp / received ...): make sure its webhook can settle it.
        if (localStatus != TransactionStatus.PROCESSING) {
            withdrawalTransactionWriter.markProcessing(reference);
            return Outcome.MARKED_PROCESSING;
        }
        return Outcome.STILL_PENDING;
    }

    private synchronized boolean dueForCheck(String reference) {
        Instant now = Instant.now();
        Instant previous = lastChecked.get(reference);
        long recheckMillis = properties.getRecheckAfterMinutes() * 60_000L;
        if (previous != null && now.toEpochMilli() - previous.toEpochMilli() < recheckMillis) {
            return false;
        }
        if (lastChecked.size() >= RECHECK_CACHE_LIMIT) {
            lastChecked.clear();
        }
        lastChecked.put(reference, now);
        return true;
    }

    private synchronized void forget(String reference) {
        lastChecked.remove(reference);
    }
}
