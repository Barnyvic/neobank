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
}
