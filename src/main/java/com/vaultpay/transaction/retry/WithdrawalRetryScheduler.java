package com.vaultpay.transaction.retry;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class WithdrawalRetryScheduler {

    private final WithdrawalRetryQueue withdrawalRetryQueue;
    private final WithdrawalRetryProcessor withdrawalRetryProcessor;
    private final WithdrawalRetryProperties properties;

    @Scheduled(fixedDelayString = "${app.withdrawal-retry.poll-interval-ms:1000}")
    public void pollDueRetries() {
        if (!properties.isEnabled()) {
            return;
        }

        List<WithdrawalRetryJob> jobs = withdrawalRetryQueue.pollDue(properties.getBatchSize());
        for (WithdrawalRetryJob job : jobs) {
            try {
                withdrawalRetryProcessor.process(job);
            } catch (Exception e) {
                log.error("Unexpected error processing withdrawal retry ref={}", job.reference(), e);
            }
        }
    }
}
