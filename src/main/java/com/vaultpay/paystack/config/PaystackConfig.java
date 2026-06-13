package com.vaultpay.paystack.config;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "app.paystack")
@Getter
@Setter
public class PaystackConfig {

    private String secretKey;
    private String baseUrl = "https://api.paystack.co";

    private int connectTimeoutMs = 5_000;
    private int readTimeoutMs = 15_000;
    private int connectionRequestTimeoutMs = 3_000;
    private int maxConnections = 50;
    private int maxConnectionsPerRoute = 20;

    @PostConstruct
    void validate() {
        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalStateException("PAYSTACK_SECRET_KEY must be set");
        }
    }
}
