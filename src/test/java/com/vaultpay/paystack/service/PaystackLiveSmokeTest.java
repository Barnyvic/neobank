package com.vaultpay.paystack.service;

import com.vaultpay.paystack.config.PaystackConfig;
import com.vaultpay.paystack.config.PaystackHttpConfig;
import com.vaultpay.paystack.dto.InitializePaymentResponse;
import com.vaultpay.paystack.dto.VerifyPaymentResponse;
import com.vaultpay.paystack.service.impl.PaystackServiceImpl;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Talks to the real Paystack API in TEST mode. It only runs when PAYSTACK_TEST_KEY is set, and it
 * refuses any key that is not an sk_test_ key, so it can never touch live money.
 *
 * <pre>PAYSTACK_TEST_KEY=sk_test_... mvn test -Dtest=PaystackLiveSmokeTest</pre>
 *
 * It does not initiate transfers (test mode caps live account resolves at 3 per day).
 */
@EnabledIfEnvironmentVariable(named = "PAYSTACK_TEST_KEY", matches = "sk_test_.+")
@DisplayName("Paystack live smoke test (test mode)")
class PaystackLiveSmokeTest {

    private static String key;
    private static PaystackServiceImpl service;

    @BeforeAll
    static void connect() {
        key = System.getenv("PAYSTACK_TEST_KEY");
        assumeTrue(key != null && key.startsWith("sk_test_"), "only sk_test_ keys are allowed");
        PaystackConfig config = new PaystackConfig();
        config.setSecretKey(key);
        service = new PaystackServiceImpl(config, new PaystackHttpConfig().paystackRestTemplate(config));
    }

    @Test
    @DisplayName("funding: initialize a payment, then verify it (DTOs parse the real responses)")
    void initializeAndVerifyPayment() {
        String reference = "SMOKE-" + System.nanoTime();

        InitializePaymentResponse init = service.initializePayment(
                "smoke@example.com", new BigDecimal("500000"), reference, "NGN");

        assertThat(init.isStatus()).isTrue();
        assertThat(init.getData().getReference()).isEqualTo(reference);
        assertThat(init.getData().getAuthorizationUrl()).startsWith("https://checkout.paystack.com/");

        VerifyPaymentResponse verify = service.verifyPayment(reference);

        assertThat(verify.isStatus()).isTrue();
        assertThat(verify.getData().getReference()).isEqualTo(reference);
        assertThat(verify.getData().getStatus()).isEqualTo("abandoned"); // nobody paid
        assertThat(verify.getData().getAmount()).isEqualByComparingTo("500000");
        assertThat(verify.getData().getCurrency()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("sweeper: verifying a transfer that was never created is 'not found', not an error")
    void unknownTransferIsEmpty() {
        assertThat(service.verifyTransfer("WTH-NEVER-CREATED-" + System.nanoTime())).isEmpty();
    }

    @Test
    @DisplayName("webhooks: a payload signed with the key verifies; any tampering does not")
    void webhookSignature() throws Exception {
        String payload = "{\"event\":\"charge.success\",\"data\":{\"reference\":\"FND-1\",\"amount\":500000,\"currency\":\"NGN\"}}";
        Mac mac = Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
        String signature = HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));

        assertThat(service.verifyWebhookSignature(payload, signature)).isTrue();
        assertThat(service.verifyWebhookSignature(payload.replace("500000", "5"), signature)).isFalse();
        assertThat(service.verifyWebhookSignature(payload, signature.replace(signature.charAt(0), signature.charAt(0) == 'a' ? 'b' : 'a'))).isFalse();
        assertThat(service.verifyWebhookSignature(payload, "not-hex")).isFalse();
        assertThat(service.verifyWebhookSignature(payload, "")).isFalse();
    }
}
