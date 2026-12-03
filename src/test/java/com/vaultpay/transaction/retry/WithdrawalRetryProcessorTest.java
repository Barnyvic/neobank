package com.vaultpay.transaction.retry;

import com.vaultpay.transaction.paystack.PaystackOutboundService;
import com.vaultpay.transaction.service.impl.WithdrawalTransactionWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("WithdrawalRetryProcessor Tests")
class WithdrawalRetryProcessorTest {

    @Mock
    private PaystackOutboundService paystackOutboundService;

    @Mock
    private WithdrawalTransactionWriter withdrawalTransactionWriter;

    @Mock
    private WithdrawalRetryQueue withdrawalRetryQueue;

    private WithdrawalRetryProperties properties;

    private WithdrawalRetryProcessor processor;

    @BeforeEach
    void setUp() {
        properties = new WithdrawalRetryProperties();
        properties.setMaxRetries(3);
        properties.setBaseDelayMs(2000);
        processor = new WithdrawalRetryProcessor(
                paystackOutboundService, withdrawalTransactionWriter, withdrawalRetryQueue, properties);
    }

    private WithdrawalRetryJob createJob(int attemptNumber) {
        return new WithdrawalRetryJob(
                100L, "WTH-TEST", "058", "0123456789",
                BigDecimal.valueOf(5000), "NGN", attemptNumber);
    }

    @Nested
    @DisplayName("process")
    class Process {

        @Test
        @DisplayName("a queued retry is dropped when the gateway already completed (or we already refunded) the withdrawal")
        void shouldDropRetryWhenAlreadyResolved() {
            WithdrawalRetryJob job = createJob(2);
            org.mockito.Mockito.when(withdrawalTransactionWriter.isRetryNoLongerNeeded("WTH-TEST")).thenReturn(true);

            processor.process(job);

            org.mockito.Mockito.verifyNoInteractions(paystackOutboundService, withdrawalRetryQueue);
            org.mockito.Mockito.verify(withdrawalTransactionWriter, org.mockito.Mockito.never()).markFailedAndRefund(org.mockito.ArgumentMatchers.anyString());
            org.mockito.Mockito.verify(withdrawalTransactionWriter, org.mockito.Mockito.never()).markProcessing(org.mockito.ArgumentMatchers.anyString());
        }

        @Test
        @DisplayName("an exhausted job for an already-resolved withdrawal is not auto-refunded")
        void shouldNotRefundResolvedWithdrawalAfterExhaustion() {
            WithdrawalRetryJob job = createJob(4);
            org.mockito.Mockito.when(withdrawalTransactionWriter.isRetryNoLongerNeeded("WTH-TEST")).thenReturn(true);

            processor.process(job);

            org.mockito.Mockito.verify(withdrawalTransactionWriter, org.mockito.Mockito.never()).markFailedAndRefund(org.mockito.ArgumentMatchers.anyString());
        }

        @Test
        @DisplayName("should call Paystack then update status in separate DB transaction")
        void shouldRetryAndUpdateOnSuccess() {
            WithdrawalRetryJob job = createJob(1);

            processor.process(job);

            verify(paystackOutboundService).initiateWithdrawalRetry(
                    "058", "0123456789", BigDecimal.valueOf(5000), "WTH-TEST", "NGN", 1);
            verify(withdrawalTransactionWriter).markProcessing("WTH-TEST");
            verify(withdrawalTransactionWriter, never()).markFailedAndRefund(any());
        }

        @Test
        @DisplayName("should auto-refund when max retries exceeded")
        void shouldAutoRefundWhenMaxRetriesExceeded() {
            WithdrawalRetryJob job = createJob(4);

            processor.process(job);

            verify(withdrawalTransactionWriter).markFailedAndRefund("WTH-TEST");
            verify(paystackOutboundService, never()).initiateWithdrawalRetry(any(), any(), any(), any(), any(), anyInt());
        }

        @Test
        @DisplayName("should enqueue next retry in Redis on non-final failure")
        void shouldEnqueueRetryOnNonFinalFailure() {
            WithdrawalRetryJob job = createJob(1);

            doThrow(new RuntimeException("Paystack down"))
                    .when(paystackOutboundService)
                    .initiateWithdrawalRetry(any(), any(), any(), any(), any(), anyInt());

            processor.process(job);

            ArgumentCaptor<WithdrawalRetryJob> jobCaptor = ArgumentCaptor.forClass(WithdrawalRetryJob.class);
            verify(withdrawalRetryQueue).schedule(jobCaptor.capture(), any(Instant.class));
            assertThat(jobCaptor.getValue().attemptNumber()).isEqualTo(2);
            assertThat(jobCaptor.getValue().reference()).isEqualTo("WTH-TEST");
            verify(withdrawalTransactionWriter, never()).markFailedAndRefund(any());
        }

        @Test
        @DisplayName("should auto-refund on final retry failure")
        void shouldAutoRefundOnFinalRetryFailure() {
            WithdrawalRetryJob job = createJob(3);

            doThrow(new RuntimeException("Paystack down"))
                    .when(paystackOutboundService)
                    .initiateWithdrawalRetry(any(), any(), any(), any(), any(), anyInt());

            processor.process(job);

            verify(withdrawalTransactionWriter).markFailedAndRefund("WTH-TEST");
            verify(withdrawalRetryQueue, never()).schedule(any(), any());
        }
    }
}
