package com.vaultpay.transaction.retry;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.withdrawal-retry")
@Getter
@Setter
public class WithdrawalRetryProperties {

    private boolean enabled = true;
    private long pollIntervalMs = 1000;
    private long baseDelayMs = 2000;
    private int maxRetries = 3;
    private int batchSize = 10;

    /** Sweep for withdrawals whose retry job was lost or whose webhook never arrived. */
    private boolean reconcileEnabled = true;
    private long reconcileIntervalMs = 60_000;
    /** PENDING_EXTERNAL / EXTERNAL_FAILED older than this are checked against the gateway. */
    private long stuckAfterMinutes = 15;
    /** PROCESSING (waiting for a webhook) older than this is checked against the gateway. */
    private long processingStuckAfterMinutes = 120;
    private int reconcileBatchSize = 50;
    /** Do not ask the gateway about the same withdrawal more often than this. */
    private long recheckAfterMinutes = 10;
}
