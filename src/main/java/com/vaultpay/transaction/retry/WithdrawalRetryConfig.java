package com.vaultpay.transaction.retry;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(WithdrawalRetryProperties.class)
public class WithdrawalRetryConfig {
}
