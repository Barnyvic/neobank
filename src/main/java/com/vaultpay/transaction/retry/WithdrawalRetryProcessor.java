package com.vaultpay.transaction.retry;

import com.vaultpay.transaction.paystack.PaystackOutboundService;
import com.vaultpay.transaction.service.impl.WithdrawalTransactionWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalRetryProcessor {

    private final PaystackOutboundService paystackOutboundService;
    private final WithdrawalTransactionWriter withdrawalTransactionWriter;
    private final WithdrawalRetryQueue withdrawalRetryQueue;
    private final WithdrawalRetryProperties properties;

    public void process(WithdrawalRetryJob job) {
        String reference = job.reference();
        int currentAttempt = job.attemptNumber();

        log.info("Processing withdrawal retry: ref={}, attempt={}/{}",
                reference, currentAttempt, properties.getMaxRetries());

        if (withdrawalTransactionWriter.isRetryNoLongerNeeded(reference)) {
            log.info("Dropping withdrawal retry, transaction already resolved: ref={}", reference);
            return;
        }

        if (currentAttempt > properties.getMaxRetries()) {
            log.warn("Max retries exhausted for ref={}, initiating auto-refund", reference);
            withdrawalTransactionWriter.markFailedAndRefund(reference);
            return;
        }

        try {
            paystackOutboundService.initiateWithdrawalRetry(
                    job.bankCode(),
                    job.accountNumber(),
                    job.amount(),
                    reference,
                    job.currency(),
                    currentAttempt);
            withdrawalTransactionWriter.markProcessing(reference);
            log.info("Withdrawal retry succeeded: ref={}, attempt={}", reference, currentAttempt);
        } catch (Exception e) {
            log.error("Withdrawal retry failed: ref={}, attempt={}, error={}",
                    reference, currentAttempt, e.getMessage());

            if (currentAttempt >= properties.getMaxRetries()) {
                log.warn("Final retry exhausted for ref={}, initiating auto-refund", reference);
                withdrawalTransactionWriter.markFailedAndRefund(reference);
            } else {
                scheduleRetry(job);
            }
        }
    }

    private void scheduleRetry(WithdrawalRetryJob job) {
        long delay = properties.getBaseDelayMs() * (1L << (job.attemptNumber() - 1));
        Instant executeAt = Instant.now().plusMillis(delay);
        withdrawalRetryQueue.schedule(job.nextAttempt(), executeAt);
        log.debug("Queued withdrawal retry {} for ref={} at {}", job.attemptNumber() + 1, job.reference(), executeAt);
    }
}
