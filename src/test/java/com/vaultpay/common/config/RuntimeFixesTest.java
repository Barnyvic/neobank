package com.vaultpay.common.config;

import com.vaultpay.common.audit.AuditInterceptor;
import com.vaultpay.common.exception.GlobalExceptionHandler;
import com.vaultpay.transaction.enums.StatementExportFormat;
import com.vaultpay.wallet.dto.response.WalletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Regression tests for defects that only showed up when the app ran against real Postgres/Redis
 * (unit tests with mocks never exercised them).
 */
@DisplayName("Fixes found by running the full stack")
class RuntimeFixesTest {

    // ---- Redis cache: java.time + records ----
    @Test
    @DisplayName("cached DTOs with LocalDateTime serialise and come back as the same record type")
    void cacheRoundTripsRecordsWithDates() {
        GenericJackson2JsonRedisSerializer serializer = new GenericJackson2JsonRedisSerializer(CacheConfig.cacheObjectMapper());
        WalletResponse original = new WalletResponse(
                3L, "2752551676", "NGN", new BigDecimal("5000.0000"), "ACTIVE", LocalDateTime.of(2026, 12, 3, 8, 22, 1));

        byte[] bytes = serializer.serialize(original);
        Object restored = serializer.deserialize(bytes);

        assertThat(restored).isInstanceOf(WalletResponse.class).isEqualTo(original);
    }

    @Test
    @DisplayName("lists of cached DTOs round-trip too (GET /wallets)")
    void cacheRoundTripsLists() {
        GenericJackson2JsonRedisSerializer serializer = new GenericJackson2JsonRedisSerializer(CacheConfig.cacheObjectMapper());
        List<WalletResponse> original = List.of(
                new WalletResponse(1L, "1111111111", "NGN", BigDecimal.ONE, "ACTIVE", LocalDateTime.now()),
                new WalletResponse(2L, "2222222222", "USD", BigDecimal.TEN, "FROZEN", LocalDateTime.now()));

        Object restored = serializer.deserialize(serializer.serialize(original));

        assertThat(restored).isEqualTo(original);
    }

    @Test
    @DisplayName("dates are stored as ISO text, not epoch arrays")
    void cacheWritesIsoDates() {
        GenericJackson2JsonRedisSerializer serializer = new GenericJackson2JsonRedisSerializer(CacheConfig.cacheObjectMapper());

        String json = new String(serializer.serialize(Map.of("at", LocalDateTime.of(2026, 1, 2, 3, 4, 5))));

        assertThat(json).contains("2026-01-02T03:04:05");
    }

    // ---- statement format binding ----
    @Test
    @DisplayName("format is accepted in any case, including the documented lower-case default")
    void exportFormatIsCaseInsensitive() {
        assertThat(StatementExportFormat.from("csv")).isEqualTo(StatementExportFormat.CSV);
        assertThat(StatementExportFormat.from("CSV")).isEqualTo(StatementExportFormat.CSV);
        assertThat(StatementExportFormat.from(" Pdf ")).isEqualTo(StatementExportFormat.PDF);
    }

    @Test
    @DisplayName("an unknown format is rejected")
    void exportFormatRejectsUnknown() {
        assertThatThrownBy(() -> StatementExportFormat.from("xlsx")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StatementExportFormat.from(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Spring binds ?format=csv through the registered converter")
    void springConvertsLowerCaseFormat() {
        DefaultFormattingConversionService conversion = new DefaultFormattingConversionService();
        new WebConfig(mock(AuditInterceptor.class)).addFormatters(conversion);

        assertThat(conversion.convert("csv", StatementExportFormat.class)).isEqualTo(StatementExportFormat.CSV);
        assertThat(conversion.convert("PDF", StatementExportFormat.class)).isEqualTo(StatementExportFormat.PDF);
    }

    // ---- bad parameters are 400, not 500 ----
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/wallets/1/statement");

    @Test
    @DisplayName("an unparseable parameter is a 400 that names the parameter and leaks no internals")
    void typeMismatchIs400() throws Exception {
        var ex = new MethodArgumentTypeMismatchException(
                "xlsx", StatementExportFormat.class, "format",
                new MethodParameter(String.class.getMethod("length"), -1), new IllegalArgumentException("secret internals"));

        var response = handler.handleBadParameter(ex, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().getErrorCode()).isEqualTo("VALIDATION_ERROR");
        assertThat(response.getBody().getMessage()).contains("format").doesNotContain("secret internals");
    }

    @Test
    @DisplayName("a missing required parameter is a 400")
    void missingParameterIs400() {
        var response = handler.handleBadParameter(new MissingServletRequestParameterException("from", "LocalDateTime"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().getMessage()).contains("from");
    }
}
