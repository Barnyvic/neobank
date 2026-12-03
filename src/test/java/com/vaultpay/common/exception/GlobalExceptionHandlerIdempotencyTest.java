package com.vaultpay.common.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("GlobalExceptionHandler: database uniqueness races")
class GlobalExceptionHandlerIdempotencyTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final HttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/transactions/transfer");

    @Test
    @DisplayName("losing an idempotency-key race is a 409 DUPLICATE_TRANSACTION, not a 500")
    void idempotencyKeyRaceIsConflict() {
        var cause = new RuntimeException(
                "ERROR: duplicate key value violates unique constraint \"transactions_idempotency_key_key\"");
        var response = handler.handleDataIntegrityViolation(new DataIntegrityViolationException("x", cause), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getErrorCode()).isEqualTo("DUPLICATE_TRANSACTION");
    }

    @Test
    @DisplayName("any other integrity violation stays a generic 500 and leaks nothing")
    void otherViolationsStayInternalErrors() {
        var cause = new RuntimeException("ERROR: null value in column \"secret_column\" violates not-null constraint");
        var response = handler.handleDataIntegrityViolation(new DataIntegrityViolationException("x", cause), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().getMessage()).doesNotContain("secret_column");
    }
}
