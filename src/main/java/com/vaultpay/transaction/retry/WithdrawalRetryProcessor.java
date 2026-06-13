package com.vaultpay.transaction.retry;

import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.paystack.dto.TransferRecipientResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.RefundService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalRetryProcessor {

    private final PaystackService paystackService;
    private final TransactionRepository transactionRepository;
    private final RefundService refundService;
    private final WithdrawalRetryQueue withdrawalRetryQueue;
    private final WithdrawalRetryProperties properties;

    public void process(WithdrawalRetryJob job) {
        String reference = job.reference();
        int currentAttempt = job.attemptNumber();

        log.info("Processing withdrawal retry: ref={}, attempt={}/{}",
                reference, currentAttempt, properties.getMaxRetries());

        if (currentAttempt > properties.getMaxRetries()) {
            log.warn("Max retries exhausted for ref={}, initiating auto-refund", reference);
            markFailed(reference);
            refundService.reverseTransaction(reference);
            return;
        }

        try {
            TransferRecipientResponse recipientResponse = paystackService.createTransferRecipient(
                    job.bankCode(), job.accountNumber(), "VaultPay User");

            BigDecimal amountInKobo = job.amount().multiply(BigDecimal.valueOf(100));
            paystackService.initiateTransfer(
                    recipientResponse.getData().getRecipientCode(),
                    amountInKobo, reference, "Withdrawal retry #" + currentAttempt, job.currency());

            Transaction transaction = transactionRepository.findByReference(reference)
                    .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));
            transaction.setStatus(TransactionStatus.PROCESSING);
            transactionRepository.save(transaction);

            log.info("Withdrawal retry succeeded: ref={}, attempt={}", reference, currentAttempt);
        } catch (Exception e) {
            log.error("Withdrawal retry failed: ref={}, attempt={}, error={}",
                    reference, currentAttempt, e.getMessage());

            if (currentAttempt >= properties.getMaxRetries()) {
                log.warn("Final retry exhausted for ref={}, initiating auto-refund", reference);
                markFailed(reference);
                refundService.reverseTransaction(reference);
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

    private void markFailed(String reference) {
        transactionRepository.findByReference(reference).ifPresent(txn -> {
            txn.setStatus(TransactionStatus.FAILED);
            transactionRepository.save(txn);
        });
    }
}
