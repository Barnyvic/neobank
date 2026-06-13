package com.vaultpay.transaction.retry;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.paystack.dto.InitiateTransferResponse;
import com.vaultpay.paystack.dto.TransferRecipientResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.RefundService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("WithdrawalRetryProcessor Tests")
class WithdrawalRetryProcessorTest {

    @Mock
    private PaystackService paystackService;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private RefundService refundService;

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
                paystackService, transactionRepository, refundService, withdrawalRetryQueue, properties);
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
        @DisplayName("should retry and update to PROCESSING on success")
        void shouldRetryAndUpdateOnSuccess() {
            WithdrawalRetryJob job = createJob(1);

            TransferRecipientResponse.RecipientData recipientData = new TransferRecipientResponse.RecipientData();
            recipientData.setRecipientCode("RCP_test123");
            TransferRecipientResponse recipientResponse = new TransferRecipientResponse();
            recipientResponse.setStatus(true);
            recipientResponse.setData(recipientData);

            InitiateTransferResponse.TransferData transferData = new InitiateTransferResponse.TransferData();
            transferData.setTransferCode("TRF_test123");
            InitiateTransferResponse transferResponse = new InitiateTransferResponse();
            transferResponse.setStatus(true);
            transferResponse.setData(transferData);

            when(paystackService.createTransferRecipient("058", "0123456789", "VaultPay User"))
                    .thenReturn(recipientResponse);
            when(paystackService.initiateTransfer(eq("RCP_test123"), any(), eq("WTH-TEST"), anyString(), eq("NGN")))
                    .thenReturn(transferResponse);

            Transaction txn = Transaction.builder()
                    .id(100L).reference("WTH-TEST").status(TransactionStatus.EXTERNAL_FAILED)
                    .transactionType(TransactionType.WITHDRAWAL).amount(BigDecimal.valueOf(5000))
                    .currency("NGN").build();
            when(transactionRepository.findByReference("WTH-TEST")).thenReturn(Optional.of(txn));
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

            processor.process(job);

            assertThat(txn.getStatus()).isEqualTo(TransactionStatus.PROCESSING);
            verify(refundService, never()).reverseTransaction(any());
        }

        @Test
        @DisplayName("should auto-refund when max retries exceeded")
        void shouldAutoRefundWhenMaxRetriesExceeded() {
            WithdrawalRetryJob job = createJob(4);

            Transaction txn = Transaction.builder()
                    .id(100L).reference("WTH-TEST").status(TransactionStatus.EXTERNAL_FAILED)
                    .transactionType(TransactionType.WITHDRAWAL).amount(BigDecimal.valueOf(5000))
                    .currency("NGN").build();
            when(transactionRepository.findByReference("WTH-TEST")).thenReturn(Optional.of(txn));
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

            processor.process(job);

            assertThat(txn.getStatus()).isEqualTo(TransactionStatus.FAILED);
            verify(refundService).reverseTransaction("WTH-TEST");
            verify(paystackService, never()).createTransferRecipient(any(), any(), any());
        }

        @Test
        @DisplayName("should enqueue next retry in Redis on non-final failure")
        void shouldEnqueueRetryOnNonFinalFailure() {
            WithdrawalRetryJob job = createJob(1);

            when(paystackService.createTransferRecipient(any(), any(), any()))
                    .thenThrow(new BusinessException("Paystack down", HttpStatus.SERVICE_UNAVAILABLE));

            processor.process(job);

            ArgumentCaptor<WithdrawalRetryJob> jobCaptor = ArgumentCaptor.forClass(WithdrawalRetryJob.class);
            verify(withdrawalRetryQueue).schedule(jobCaptor.capture(), any(Instant.class));
            assertThat(jobCaptor.getValue().attemptNumber()).isEqualTo(2);
            assertThat(jobCaptor.getValue().reference()).isEqualTo("WTH-TEST");
            verify(refundService, never()).reverseTransaction(any());
        }

        @Test
        @DisplayName("should auto-refund on final retry failure")
        void shouldAutoRefundOnFinalRetryFailure() {
            WithdrawalRetryJob job = createJob(3);

            when(paystackService.createTransferRecipient(any(), any(), any()))
                    .thenThrow(new BusinessException("Paystack down", HttpStatus.SERVICE_UNAVAILABLE));

            Transaction txn = Transaction.builder()
                    .id(100L).reference("WTH-TEST").status(TransactionStatus.EXTERNAL_FAILED)
                    .transactionType(TransactionType.WITHDRAWAL).amount(BigDecimal.valueOf(5000))
                    .currency("NGN").build();
            when(transactionRepository.findByReference("WTH-TEST")).thenReturn(Optional.of(txn));
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

            processor.process(job);

            assertThat(txn.getStatus()).isEqualTo(TransactionStatus.FAILED);
            verify(refundService).reverseTransaction("WTH-TEST");
            verify(withdrawalRetryQueue, never()).schedule(any(), any());
        }
    }
}
