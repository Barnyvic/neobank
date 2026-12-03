package com.vaultpay.transaction.retry;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class StuckWithdrawalScheduler {

    private final StuckWithdrawalReconciler reconciler;
    private final WithdrawalRetryProperties properties;

    @Scheduled(
            initialDelayString = "${app.withdrawal-retry.reconcile-interval-ms:60000}",
            fixedDelayString = "${app.withdrawal-retry.reconcile-interval-ms:60000}")
    public void sweep() {
        if (!properties.isReconcileEnabled()) {
            return;
        }
        try {
            int examined = reconciler.sweep();
            if (examined > 0) {
                log.info("Stuck-withdrawal sweep examined {} withdrawal(s)", examined);
            }
        } catch (Exception e) {
            log.error("Stuck-withdrawal sweep failed", e);
        }
    }
}
