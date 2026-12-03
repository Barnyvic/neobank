package com.vaultpay.paystack.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.service.RefundService;
import com.vaultpay.transaction.service.TransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@DisplayName("Paystack webhook controller")
class PaystackWebhookControllerTest {

    @Mock private PaystackService paystackService;
    @Mock private TransactionService transactionService;
    @Mock private RefundService refundService;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(
                new PaystackWebhookController(paystackService, transactionService, refundService, new ObjectMapper())).build();
    }

    private org.springframework.test.web.servlet.ResultActions send(String body) throws Exception {
        return mvc.perform(post("/api/v1/paystack/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("x-paystack-signature", "sig")
                .content(body));
    }

    private static String event(String name, String reference, String extraData) {
        return "{\"event\":\"" + name + "\",\"data\":{\"reference\":\"" + reference + "\",\"id\":123" + extraData + "}}";
    }

    @Test
    @DisplayName("an invalid signature is rejected before anything is processed")
    void invalidSignature() throws Exception {
        when(paystackService.verifyWebhookSignature(anyString(), anyString())).thenReturn(false);

        send(event("charge.success", "FND-1", "")).andExpect(status().isBadRequest());
        verifyNoInteractions(transactionService, refundService);
    }

    @Test
    @DisplayName("charge.success passes the paid amount and currency for verification")
    void chargeSuccessPassesAmount() throws Exception {
        when(paystackService.verifyWebhookSignature(anyString(), anyString())).thenReturn(true);

        send(event("charge.success", "FND-1", ",\"amount\":500000,\"currency\":\"NGN\"")).andExpect(status().isOk());

        verify(transactionService).completeFunding(eq("FND-1"), eq("123"), eq(new BigDecimal("500000")), eq("NGN"));
    }

    @Test
    @DisplayName("an unknown reference is acknowledged so Paystack stops redelivering it")
    void unknownReferenceIsAcknowledged() throws Exception {
        when(paystackService.verifyWebhookSignature(anyString(), anyString())).thenReturn(true);
        when(transactionService.completeFunding(anyString(), anyString(), any(), any()))
                .thenThrow(new ResourceNotFoundException("Transaction", "FND-X"));

        send(event("charge.success", "FND-X", ",\"amount\":100,\"currency\":\"NGN\"")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("a deterministic business rejection (e.g. amount mismatch) is acknowledged, not retried")
    void businessRejectionIsAcknowledged() throws Exception {
        when(paystackService.verifyWebhookSignature(anyString(), anyString())).thenReturn(true);
        when(transactionService.completeFunding(anyString(), anyString(), any(), any()))
                .thenThrow(new BusinessException("mismatch", HttpStatus.CONFLICT, ErrorCode.CONFLICT));

        send(event("charge.success", "FND-1", ",\"amount\":1,\"currency\":\"NGN\"")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("an internal inconsistency (5xx business error) asks Paystack to retry")
    void internalErrorIsRetried() throws Exception {
        when(paystackService.verifyWebhookSignature(anyString(), anyString())).thenReturn(true);
        when(transactionService.completeFunding(anyString(), anyString(), any(), any()))
                .thenThrow(new BusinessException("Ledger account not found", HttpStatus.INTERNAL_SERVER_ERROR));

        send(event("charge.success", "FND-1", ",\"amount\":1,\"currency\":\"NGN\"")).andExpect(status().isInternalServerError());
    }

    @Test
    @DisplayName("an unexpected exception asks Paystack to retry")
    void unexpectedExceptionIsRetried() throws Exception {
        when(paystackService.verifyWebhookSignature(anyString(), anyString())).thenReturn(true);
        when(transactionService.completeWithdrawal(anyString())).thenThrow(new IllegalStateException("db down"));

        send(event("transfer.success", "WTH-1", "")).andExpect(status().isInternalServerError());
    }

    @Test
    @DisplayName("transfer.reversed and transfer.failed both trigger a reversal")
    void transferReversalEvents() throws Exception {
        when(paystackService.verifyWebhookSignature(anyString(), anyString())).thenReturn(true);

        send(event("transfer.reversed", "WTH-1", "")).andExpect(status().isOk());
        send(event("transfer.failed", "WTH-2", "")).andExpect(status().isOk());

        verify(refundService).reverseTransaction("WTH-1");
        verify(refundService).reverseTransaction("WTH-2");
    }

    @Test
    @DisplayName("unhandled events are acknowledged and ignored")
    void unhandledEvent() throws Exception {
        when(paystackService.verifyWebhookSignature(anyString(), anyString())).thenReturn(true);

        send(event("customeridentification.success", "X", "")).andExpect(status().isOk());
        verify(transactionService, never()).completeFunding(anyString(), anyString());
        verifyNoInteractions(refundService);
    }
}
