package com.vaultpay.fraud.rule;

import com.vaultpay.fraud.config.FraudProperties;
import com.vaultpay.fraud.dto.FraudCheckContext;
import com.vaultpay.fraud.enums.FraudRuleType;
import com.vaultpay.fraud.enums.FraudSeverity;
import com.vaultpay.transaction.repository.TransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
@DisplayName("Fraud rules are currency aware")
class CurrencyAwareFraudRulesTest {

    @Mock private TransactionRepository transactionRepository;

    private FraudProperties properties;

    @BeforeEach
    void setUp() {
        properties = new FraudProperties(); // NGN limits: single 5,000,000; daily 10,000,000; large withdrawal 1,000,000
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static FraudCheckContext transfer(String amount, String currency) {
        return FraudCheckContext.forTransfer(1L, bd(amount), currency, "9999999999");
    }

    private static FraudCheckContext withdrawal(String amount, String currency) {
        return FraudCheckContext.forWithdrawal(1L, 2L, bd(amount), currency, "058", "0123456789");
    }

    // ---------- conversion ----------
    @Test
    @DisplayName("toBase converts by the configured rate; NGN is 1:1")
    void toBase() {
        assertThat(properties.toBase(bd("100"), "NGN")).isEqualByComparingTo("100");
        assertThat(properties.toBase(bd("2"), "USD")).isEqualByComparingTo("3000");
        assertThat(properties.toBase(bd("1"), "usd")).isEqualByComparingTo("1500");
    }

    @Test
    @DisplayName("an unknown or missing currency fails closed instead of being treated as naira")
    void unknownCurrencyFailsClosed() {
        assertThatThrownBy(() -> properties.toBase(bd("1"), "XYZ")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> properties.toBase(bd("1"), null)).isInstanceOf(IllegalStateException.class);
    }

    // ---------- single transaction ----------
    @Test
    @DisplayName("5,000 USD (7.5m NGN) breaches the 5m cap that 5,000 NGN does not")
    void singleTransactionLimit() {
        SingleTransactionLimitRule rule = new SingleTransactionLimitRule(properties);

        assertThat(rule.evaluate(transfer("5000", "NGN"))).isEmpty();
        var result = rule.evaluate(transfer("5000", "USD"));
        assertThat(result).isPresent();
        assertThat(result.get().ruleType()).isEqualTo(FraudRuleType.SINGLE_TRANSACTION_LIMIT);
        assertThat(result.get().severity()).isEqualTo(FraudSeverity.BLOCK);
    }

    @Test
    @DisplayName("an amount just under the cap in its own currency passes")
    void singleTransactionJustUnder() {
        SingleTransactionLimitRule rule = new SingleTransactionLimitRule(properties);

        assertThat(rule.evaluate(transfer("3333", "USD"))).isEmpty();   // 4,999,500 NGN
        assertThat(rule.evaluate(transfer("3334", "USD"))).isPresent(); // 5,001,000 NGN
    }

    // ---------- large withdrawal ----------
    @Test
    @DisplayName("a 1,000 USD withdrawal is flagged for review like a 1.5m NGN one")
    void largeWithdrawal() {
        LargeWithdrawalRule rule = new LargeWithdrawalRule(properties);

        assertThat(rule.evaluate(withdrawal("1000", "NGN"))).isEmpty();
        assertThat(rule.evaluate(withdrawal("1000", "USD"))).isPresent();
        assertThat(rule.evaluate(withdrawal("1000", "USD")).get().severity()).isEqualTo(FraudSeverity.REVIEW);
    }

    // ---------- new recipient ----------
    @Test
    @DisplayName("new-recipient review threshold is compared in naira terms")
    void newRecipient() {
        NewRecipientRule rule = new NewRecipientRule(properties, transactionRepository);
        lenient().when(transactionRepository.countCompletedTransfersToRecipient(anyLong(), any())).thenReturn(0L);

        assertThat(rule.evaluate(transfer("400000", "NGN"))).isEmpty();   // under 500,000
        assertThat(rule.evaluate(transfer("400", "USD"))).isPresent();    // 600,000 NGN
    }

    // ---------- daily outbound ----------
    private void spent(Object[]... rows) {
        lenient().when(transactionRepository.sumOutboundAmountByCurrencySince(anyLong(), any(LocalDateTime.class)))
                .thenReturn(List.of(rows));
    }

    @Test
    @DisplayName("spend in several currencies is converted and added before comparing with the daily limit")
    void dailyOutboundMixedCurrencies() {
        DailyOutboundLimitRule rule = new DailyOutboundLimitRule(properties, transactionRepository);
        // 4m NGN + 2,000 USD (3m NGN) already spent today = 7m NGN
        spent(new Object[]{"NGN", bd("4000000")}, new Object[]{"USD", bd("2000")});

        assertThat(rule.evaluate(transfer("2900000", "NGN"))).isEmpty();      // 9.9m <= 10m
        assertThat(rule.evaluate(transfer("3100000", "NGN"))).isPresent();    // 10.1m > 10m
        assertThat(rule.evaluate(transfer("2000", "USD"))).isEmpty();         // +3m => exactly 10m is allowed
        assertThat(rule.evaluate(transfer("2001", "USD"))).isPresent();       // +3,001,500 => over
    }

    @Test
    @DisplayName("exactly reaching the daily limit is allowed, one naira over is blocked")
    void dailyOutboundBoundary() {
        DailyOutboundLimitRule rule = new DailyOutboundLimitRule(properties, transactionRepository);
        spent(new Object[]{"NGN", bd("9000000")});

        assertThat(rule.evaluate(transfer("1000000", "NGN"))).isEmpty();
        assertThat(rule.evaluate(transfer("1000001", "NGN"))).isPresent();
    }

    @Test
    @DisplayName("spending in a foreign currency no longer hides behind a naira-only sum")
    void dailyOutboundForeignHistory() {
        DailyOutboundLimitRule rule = new DailyOutboundLimitRule(properties, transactionRepository);
        spent(new Object[]{"USD", bd("6000")}); // 9m NGN

        assertThat(rule.evaluate(transfer("999999", "NGN"))).isEmpty();
        assertThat(rule.evaluate(transfer("1000001", "NGN"))).isPresent();
    }

    @Test
    @DisplayName("no prior spend: only the new amount counts, and deposits are ignored")
    void dailyOutboundNoHistory() {
        DailyOutboundLimitRule rule = new DailyOutboundLimitRule(properties, transactionRepository);
        spent();

        assertThat(rule.evaluate(transfer("10000000", "NGN"))).isEmpty();
        assertThat(rule.evaluate(FraudCheckContext.forDeposit(1L, 2L, bd("99999999"), "NGN"))).isEmpty();
    }

    @Test
    @DisplayName("custom rates from configuration are honoured")
    void customRates() {
        properties.getRatesToBase().put("USD", bd("1000"));

        assertThat(properties.toBase(bd("5"), "USD")).isEqualByComparingTo("5000");
    }
}
