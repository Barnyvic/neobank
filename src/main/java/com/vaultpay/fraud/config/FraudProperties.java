package com.vaultpay.fraud.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.fraud")
public class FraudProperties {

    private boolean enabled = true;

    private BigDecimal maxSingleTransaction = new BigDecimal("5000000");

    private BigDecimal maxDailyOutbound = new BigDecimal("10000000");

    private int maxTransactionsPerHour = 20;

    private int maxTransactionsPerDay = 50;

    private BigDecimal newRecipientReviewThreshold = new BigDecimal("500000");

    private BigDecimal largeWithdrawalReviewThreshold = new BigDecimal("1000000");

    /**
     * Value of one unit of each currency in the base currency (NGN) that every limit above is
     * expressed in. Without this a 5,000 USD transfer was compared with the 5,000,000 NGN cap as if
     * it were 5,000 naira. Keep these roughly current (they only need to be approximate for limits).
     */
    private Map<String, BigDecimal> ratesToBase = new HashMap<>(Map.of(
            "NGN", BigDecimal.ONE,
            "USD", new BigDecimal("1500"),
            "GBP", new BigDecimal("1900"),
            "EUR", new BigDecimal("1600")));

    /** Converts an amount in {@code currency} to the base currency used by the limits. */
    public BigDecimal toBase(BigDecimal amount, String currency) {
        if (amount == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal rate = null;
        if (currency != null) {
            // Case-insensitive: Spring may lower-case map keys that come from YAML.
            for (Map.Entry<String, BigDecimal> entry : ratesToBase.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(currency)) {
                    rate = entry.getValue();
                    break;
                }
            }
        }
        if (rate == null) {
            // Fail closed: an unknown currency must not slip under the limits at a 1:1 rate.
            throw new IllegalStateException("No fraud-limit conversion rate configured for currency " + currency);
        }
        return amount.multiply(rate);
    }
}
