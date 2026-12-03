package com.vaultpay.paystack.service;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.paystack.config.PaystackConfig;
import com.vaultpay.paystack.dto.VerifyTransferResponse;
import com.vaultpay.paystack.service.impl.PaystackServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PaystackService.verifyTransfer")
class PaystackVerifyTransferTest {

    @Mock private PaystackConfig config;
    @Mock private RestTemplate restTemplate;

    private PaystackServiceImpl service;

    @BeforeEach
    void setUp() {
        when(config.getBaseUrl()).thenReturn("https://api.paystack.co");
        org.mockito.Mockito.lenient().when(config.getSecretKey()).thenReturn("sk_test_x");
        service = new PaystackServiceImpl(config, restTemplate);
    }

    private static VerifyTransferResponse body(String status) {
        VerifyTransferResponse response = new VerifyTransferResponse();
        response.setStatus(true);
        VerifyTransferResponse.TransferData data = new VerifyTransferResponse.TransferData();
        data.setStatus(status);
        response.setData(data);
        return response;
    }

    @Test
    @DisplayName("calls GET /transfer/verify/{reference} with the bearer key and returns the status")
    @SuppressWarnings("unchecked")
    void found() {
        when(restTemplate.exchange(eq("https://api.paystack.co/transfer/verify/WTH-1"), eq(HttpMethod.GET),
                any(HttpEntity.class), eq(VerifyTransferResponse.class)))
                .thenReturn(ResponseEntity.ok(body("success")));

        Optional<VerifyTransferResponse> result = service.verifyTransfer("WTH-1");

        assertThat(result).isPresent();
        assertThat(result.get().getData().getStatus()).isEqualTo("success");
        ArgumentCaptor<HttpEntity<Void>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(any(String.class), eq(HttpMethod.GET), entity.capture(), eq(VerifyTransferResponse.class));
        assertThat(entity.getValue().getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer sk_test_x");
    }

    @Test
    @DisplayName("a 404 means the gateway never created the transfer: empty, not an error")
    @SuppressWarnings("unchecked")
    void notFound() {
        when(restTemplate.exchange(any(String.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(VerifyTransferResponse.class)))
                .thenThrow(HttpClientErrorException.create(HttpStatus.NOT_FOUND, "Not Found", HttpHeaders.EMPTY, new byte[0], null));

        assertThat(service.verifyTransfer("WTH-404")).isEmpty();
    }

    @Test
    @DisplayName("an outage or timeout is an error, never 'not found' (that would trigger a refund)")
    @SuppressWarnings("unchecked")
    void outageIsAnError() {
        when(restTemplate.exchange(any(String.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(VerifyTransferResponse.class)))
                .thenThrow(new ResourceAccessException("timeout"));

        assertThatThrownBy(() -> service.verifyTransfer("WTH-1")).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("other HTTP errors (401, 429, 500) are errors, not 'not found'")
    @SuppressWarnings("unchecked")
    void otherHttpErrors() {
        for (HttpStatus status : new HttpStatus[]{HttpStatus.UNAUTHORIZED, HttpStatus.TOO_MANY_REQUESTS, HttpStatus.INTERNAL_SERVER_ERROR}) {
            when(restTemplate.exchange(any(String.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(VerifyTransferResponse.class)))
                    .thenThrow(status.is4xxClientError()
                            ? HttpClientErrorException.create(status, "x", HttpHeaders.EMPTY, new byte[0], null)
                            : org.springframework.web.client.HttpServerErrorException.create(status, "x", HttpHeaders.EMPTY, new byte[0], null));

            assertThatThrownBy(() -> service.verifyTransfer("WTH-1")).isInstanceOf(BusinessException.class);
        }
    }

    @Test
    @DisplayName("an empty or status-less body is an error, not a guess")
    @SuppressWarnings("unchecked")
    void unreadableBody() {
        when(restTemplate.exchange(any(String.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(VerifyTransferResponse.class)))
                .thenReturn(ResponseEntity.ok(new VerifyTransferResponse()));

        assertThatThrownBy(() -> service.verifyTransfer("WTH-1")).isInstanceOf(BusinessException.class);
    }
}
