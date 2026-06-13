package com.vaultpay.transaction.service;

import com.vaultpay.common.audit.AuditService;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.paystack.PaystackOutboundService;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.impl.WithdrawalServiceImpl;
import com.vaultpay.transaction.service.impl.WithdrawalTransactionWriter;
import com.vaultpay.user.service.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("WithdrawalService Tests")
class WithdrawalServiceTest {

    private static final Long USER_ID = 1L;

    @Mock private TransactionRepository transactionRepository;
    @Mock private UserService userService;
    @Mock private TransactionLockService lockService;
    @Mock private PaystackOutboundService paystackOutboundService;
    @Mock private WithdrawalTransactionWriter withdrawalTransactionWriter;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditService auditService;

    @InjectMocks
    private WithdrawalServiceImpl withdrawalService;

    @Nested
    @DisplayName("withdraw")
    class Withdraw {

        @Test
        @DisplayName("should commit ledger debit before calling Paystack")
        void shouldWithdrawAndCallPaystack() {
            WithdrawRequest request = new WithdrawRequest(1L, BigDecimal.valueOf(5000), "058", "0123456789", "1234", "idem-w1");
            WithdrawalTransactionWriter.WithdrawalInitiation initiation = new WithdrawalTransactionWriter.WithdrawalInitiation(
                    300L, "WTH-123", "NGN", "John Doe", "058", "0123456789",
                    BigDecimal.valueOf(5000), USER_ID, 1L, "Withdrawal");
            TransactionResponse processingResponse = TransactionResponse.from(Transaction.builder()
                    .id(300L).reference("WTH-123").transactionType(TransactionType.WITHDRAWAL)
                    .status(TransactionStatus.PROCESSING).amount(BigDecimal.valueOf(5000)).currency("NGN").build());

            when(withdrawalTransactionWriter.findExistingResponse("idem-w1")).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 1L)).thenReturn(true);
            when(withdrawalTransactionWriter.debitAndCreateWithdrawal(USER_ID, request)).thenReturn(initiation);
            when(withdrawalTransactionWriter.loadResponse("WTH-123")).thenReturn(processingResponse);

            TransactionResponse response = withdrawalService.withdraw(USER_ID, request);

            assertThat(response.status()).isEqualTo("PROCESSING");
            verify(withdrawalTransactionWriter).debitAndCreateWithdrawal(USER_ID, request);
            verify(paystackOutboundService).initiateWithdrawalTransfer(initiation);
            verify(withdrawalTransactionWriter).markProcessing("WTH-123");
            verify(lockService).releaseLock(USER_ID, 1L);
        }

        @Test
        @DisplayName("should schedule Redis retry when Paystack transfer fails after DB commit")
        void shouldQueueRetryWhenPaystackFails() {
            WithdrawRequest request = new WithdrawRequest(1L, BigDecimal.valueOf(5000), "058", "0123456789", "1234", null);
            WithdrawalTransactionWriter.WithdrawalInitiation initiation = new WithdrawalTransactionWriter.WithdrawalInitiation(
                    301L, "WTH-456", "NGN", "John Doe", "058", "0123456789",
                    BigDecimal.valueOf(5000), USER_ID, 1L, "Withdrawal");
            TransactionResponse failedResponse = TransactionResponse.from(Transaction.builder()
                    .id(301L).reference("WTH-456").transactionType(TransactionType.WITHDRAWAL)
                    .status(TransactionStatus.EXTERNAL_FAILED).amount(BigDecimal.valueOf(5000)).currency("NGN").build());

            when(withdrawalTransactionWriter.findExistingResponse(any())).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 1L)).thenReturn(true);
            when(withdrawalTransactionWriter.debitAndCreateWithdrawal(USER_ID, request)).thenReturn(initiation);
            doThrow(new RuntimeException("Paystack unavailable"))
                    .when(paystackOutboundService).initiateWithdrawalTransfer(initiation);
            when(withdrawalTransactionWriter.loadResponse("WTH-456")).thenReturn(failedResponse);

            TransactionResponse response = withdrawalService.withdraw(USER_ID, request);

            assertThat(response.status()).isEqualTo("EXTERNAL_FAILED");
            verify(withdrawalTransactionWriter).markExternalFailedAndScheduleRetry(initiation);
            verify(withdrawalTransactionWriter, never()).markProcessing(any());
            verify(lockService).releaseLock(USER_ID, 1L);
        }
    }

    @Nested
    @DisplayName("completeWithdrawal")
    class CompleteWithdrawal {

        @Test
        @DisplayName("should mark PROCESSING withdrawal as COMPLETED")
        void shouldCompleteWithdrawal() {
            Transaction txn = Transaction.builder()
                    .id(300L).reference("WTH-DONE").transactionType(TransactionType.WITHDRAWAL)
                    .status(TransactionStatus.PROCESSING).amount(BigDecimal.valueOf(5000))
                    .currency("NGN").build();

            when(transactionRepository.findByReference("WTH-DONE")).thenReturn(Optional.of(txn));
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

            TransactionResponse response = withdrawalService.completeWithdrawal("WTH-DONE");

            assertThat(response.status()).isEqualTo("COMPLETED");
            verify(withdrawalTransactionWriter).settleWithdrawal("WTH-DONE");
            verify(eventPublisher).publishEvent(any());
        }

        @Test
        @DisplayName("should ignore transfer.success for FAILED transaction")
        void shouldIgnoreForUnexpectedStatus() {
            Transaction txn = Transaction.builder()
                    .id(300L).reference("WTH-FAIL").transactionType(TransactionType.WITHDRAWAL)
                    .status(TransactionStatus.FAILED).amount(BigDecimal.valueOf(5000))
                    .currency("NGN").build();

            when(transactionRepository.findByReference("WTH-FAIL")).thenReturn(Optional.of(txn));

            TransactionResponse response = withdrawalService.completeWithdrawal("WTH-FAIL");

            assertThat(response.status()).isEqualTo("FAILED");
            verify(withdrawalTransactionWriter, never()).settleWithdrawal(any());
            verify(transactionRepository, never()).save(any());
            verify(eventPublisher, never()).publishEvent(any());
        }
    }
}
