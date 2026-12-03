package com.vaultpay.transaction.dto;

import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.request.TransferRequest;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Amount precision validation")
class AmountValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void init() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void close() {
        factory.close();
    }

    private static boolean valid(Object request) {
        return validator.validate(request).isEmpty();
    }

    private static FundWalletRequest fund(String amount) {
        return new FundWalletRequest(1L, new BigDecimal(amount), null);
    }

    private static TransferRequest transfer(String amount) {
        return new TransferRequest("1234567890", new BigDecimal(amount), null, "1234", null);
    }

    private static WithdrawRequest withdraw(String amount) {
        return new WithdrawRequest(1L, new BigDecimal(amount), "058", "0123456789", "1234", null);
    }

    @Test
    @DisplayName("two decimal places are accepted")
    void twoDecimalsAccepted() {
        assertThat(valid(fund("100.00"))).isTrue();
        assertThat(valid(fund("100.55"))).isTrue();
        assertThat(valid(transfer("1.01"))).isTrue();
        assertThat(valid(withdraw("250000.99"))).isTrue();
        assertThat(valid(fund("100"))).isTrue();
    }

    @Test
    @DisplayName("sub-kobo precision is rejected on every money endpoint")
    void subKoboRejected() {
        assertThat(valid(fund("100.005"))).isFalse();
        assertThat(valid(transfer("1.001"))).isFalse();
        assertThat(valid(withdraw("100.0001"))).isFalse();
    }

    @Test
    @DisplayName("absurdly large amounts are rejected")
    void hugeAmountRejected() {
        assertThat(valid(fund("1000000000000000.00"))).isFalse();
    }

    @Test
    @DisplayName("existing minimums still apply")
    void minimumsStillApply() {
        assertThat(valid(fund("99.99"))).isFalse();
        assertThat(valid(transfer("0.99"))).isFalse();
        assertThat(valid(withdraw("99.99"))).isFalse();
    }
}
