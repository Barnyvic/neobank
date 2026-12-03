package com.vaultpay.transaction.retry;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.paystack.dto.VerifyTransferResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.retry.StuckWithdrawalReconciler.Outcome;
import com.vaultpay.transaction.service.RefundService;
import com.vaultpay.transaction.service.WithdrawalService;
import com.vaultpay.transaction.service.impl.WithdrawalTransactionWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("StuckWithdrawalReconciler")
class StuckWithdrawalReconcilerTest {

    @Mock private TransactionRepository transactionRepository;
    @Mock private PaystackService paystackService;
    @Mock private WithdrawalService withdrawalService;
    @Mock private RefundService refundService;
    @Mock private WithdrawalTransactionWriter writer;

    private WithdrawalRetryProperties properties;
    private StuckWithdrawalReconciler reconciler;

    @BeforeEach
    void setUp() {
        properties = new WithdrawalRetryProperties();
        reconciler = new StuckWithdrawalReconciler(
                transactionRepository, paystackService, withdrawalService, refundService, writer, properties);
    }

    private static Transaction withdrawal(String reference, TransactionStatus status) {
        return Transaction.builder().id(1L).reference(reference).transactionType(TransactionType.WITHDRAWAL)
                .status(status).amount(BigDecimal.valueOf(5000)).currency("NGN").build();
    }

    private static Optional<VerifyTransferResponse> gateway(String status) {
        VerifyTransferResponse response = new VerifyTransferResponse();
        response.setStatus(true);
        VerifyTransferResponse.TransferData data = new VerifyTransferResponse.TransferData();
        data.setStatus(status);
        response.setData(data);
        return Optional.of(response);
    }

    // ---------------- reconcile(): one withdrawal ----------------
    @Test
    @DisplayName("gateway says success: the withdrawal is completed even though we have it as EXTERNAL_FAILED")
    void successCompletes() {
        when(paystackService.verifyTransfer("WTH-1")).thenReturn(gateway("success"));

        assertThat(reconciler.reconcile(withdrawal("WTH-1", TransactionStatus.EXTERNAL_FAILED))).isEqualTo(Outcome.COMPLETED);

        verify(withdrawalService).completeWithdrawal("WTH-1");
        verifyNoInteractions(refundService);
        verify(writer, never()).markFailedAndRefund(anyString());
    }

    @Test
    @DisplayName("gateway says failed/reversed/etc: the customer is refunded through the normal reversal path")
    void failedReverses() {
        for (String status : List.of("failed", "reversed", "rejected", "abandoned", "blocked", "FAILED")) {
            when(paystackService.verifyTransfer("WTH-2")).thenReturn(gateway(status));

            assertThat(reconciler.reconcile(withdrawal("WTH-2", TransactionStatus.PROCESSING))).isEqualTo(Outcome.REVERSED);
        }
        verify(refundService, times(6)).reverseTransaction("WTH-2");
        verifyNoInteractions(withdrawalService);
    }

    @Test
    @DisplayName("the gateway has no record and we never got as far as PROCESSING: nothing was sent, so refund")
    void notFoundRefunds() {
        when(paystackService.verifyTransfer("WTH-3")).thenReturn(Optional.empty());

        assertThat(reconciler.reconcile(withdrawal("WTH-3", TransactionStatus.EXTERNAL_FAILED))).isEqualTo(Outcome.REFUNDED_NOT_SENT);
        assertThat(reconciler.reconcile(withdrawal("WTH-3", TransactionStatus.PENDING_EXTERNAL))).isEqualTo(Outcome.REFUNDED_NOT_SENT);

        verify(writer, times(2)).markFailedAndRefund("WTH-3");
    }

    @Test
    @DisplayName("PROCESSING but unknown to the gateway is NOT auto-refunded (needs a human)")
    void processingButUnknownIsLeftAlone() {
        when(paystackService.verifyTransfer("WTH-4")).thenReturn(Optional.empty());

        assertThat(reconciler.reconcile(withdrawal("WTH-4", TransactionStatus.PROCESSING))).isEqualTo(Outcome.STILL_PENDING);

        verify(writer, never()).markFailedAndRefund(anyString());
        verifyNoInteractions(refundService, withdrawalService);
    }

    @Test
    @DisplayName("still in flight at the gateway: mark PROCESSING so its webhook can settle it, and stop retrying")
    void pendingIsMarkedProcessing() {
        for (String status : List.of("pending", "otp", "received")) {
            when(paystackService.verifyTransfer("WTH-5")).thenReturn(gateway(status));
            assertThat(reconciler.reconcile(withdrawal("WTH-5", TransactionStatus.EXTERNAL_FAILED))).isEqualTo(Outcome.MARKED_PROCESSING);
        }
        verify(writer, times(3)).markProcessing("WTH-5");
        verifyNoInteractions(refundService, withdrawalService);
    }

    @Test
    @DisplayName("already PROCESSING and still pending at the gateway: leave it")
    void processingAndPendingStays() {
        when(paystackService.verifyTransfer("WTH-6")).thenReturn(gateway("pending"));

        assertThat(reconciler.reconcile(withdrawal("WTH-6", TransactionStatus.PROCESSING))).isEqualTo(Outcome.STILL_PENDING);

        verify(writer, never()).markProcessing(anyString());
    }

    @Test
    @DisplayName("a gateway outage propagates so no money is moved on a guess")
    void gatewayOutagePropagates() {
        when(paystackService.verifyTransfer("WTH-7"))
                .thenThrow(new BusinessException("down", HttpStatus.SERVICE_UNAVAILABLE));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> reconciler.reconcile(withdrawal("WTH-7", TransactionStatus.EXTERNAL_FAILED)))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(refundService, withdrawalService);
        verify(writer, never()).markFailedAndRefund(anyString());
    }

    // ---------------- sweep(): which ones are examined ----------------
    private void stale(List<Transaction> payoutWaiting, List<Transaction> processing) {
        lenient().when(transactionRepository.findByTransactionTypeAndStatusInAndUpdatedAtBeforeOrderByUpdatedAtAsc(
                eq(TransactionType.WITHDRAWAL),
                eq(EnumSet.of(TransactionStatus.PENDING_EXTERNAL, TransactionStatus.EXTERNAL_FAILED)),
                any(LocalDateTime.class), any(Pageable.class))).thenReturn(payoutWaiting);
        lenient().when(transactionRepository.findByTransactionTypeAndStatusInAndUpdatedAtBeforeOrderByUpdatedAtAsc(
                eq(TransactionType.WITHDRAWAL),
                eq(EnumSet.of(TransactionStatus.PROCESSING)),
                any(LocalDateTime.class), any(Pageable.class))).thenReturn(processing);
    }

    @Test
    @DisplayName("a sweep examines stale payouts and stale PROCESSING withdrawals")
    void sweepExaminesBothGroups() {
        stale(List.of(withdrawal("WTH-A", TransactionStatus.EXTERNAL_FAILED)),
                List.of(withdrawal("WTH-B", TransactionStatus.PROCESSING)));
        when(paystackService.verifyTransfer("WTH-A")).thenReturn(gateway("success"));
        when(paystackService.verifyTransfer("WTH-B")).thenReturn(gateway("failed"));

        assertThat(reconciler.sweep()).isEqualTo(2);

        verify(withdrawalService).completeWithdrawal("WTH-A");
        verify(refundService).reverseTransaction("WTH-B");
    }

    @Test
    @DisplayName("the same withdrawal is not re-checked within the recheck window")
    void sweepThrottlesRechecks() {
        stale(List.of(withdrawal("WTH-C", TransactionStatus.PROCESSING)), List.of());
        when(paystackService.verifyTransfer("WTH-C")).thenReturn(gateway("pending"));

        assertThat(reconciler.sweep()).isEqualTo(1);
        assertThat(reconciler.sweep()).isZero();

        verify(paystackService, times(1)).verifyTransfer("WTH-C");
    }

    @Test
    @DisplayName("one failing lookup does not stop the others, and is retried on the next sweep")
    void sweepSurvivesFailures() {
        stale(List.of(withdrawal("WTH-D", TransactionStatus.EXTERNAL_FAILED), withdrawal("WTH-E", TransactionStatus.EXTERNAL_FAILED)),
                List.of());
        when(paystackService.verifyTransfer("WTH-D")).thenThrow(new BusinessException("down", HttpStatus.SERVICE_UNAVAILABLE));
        when(paystackService.verifyTransfer("WTH-E")).thenReturn(gateway("success"));

        assertThat(reconciler.sweep()).isEqualTo(2);
        verify(withdrawalService).completeWithdrawal("WTH-E");

        // D failed, so it is not parked behind the recheck window
        org.mockito.Mockito.doReturn(gateway("success")).when(paystackService).verifyTransfer("WTH-D");
        assertThat(reconciler.sweep()).isEqualTo(1);
        verify(withdrawalService).completeWithdrawal("WTH-D");
    }

    @Test
    @DisplayName("nothing stale means no gateway calls")
    void sweepNothingStale() {
        stale(List.of(), List.of());

        assertThat(reconciler.sweep()).isZero();
        verifyNoInteractions(paystackService);
    }

    @Test
    @DisplayName("the cut-offs come from the configuration")
    void cutoffsFromConfig() {
        properties.setStuckAfterMinutes(7);
        properties.setProcessingStuckAfterMinutes(90);
        stale(List.of(), List.of());

        LocalDateTime before = LocalDateTime.now();
        reconciler.sweep();

        org.mockito.ArgumentCaptor<LocalDateTime> cutoff = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
        verify(transactionRepository, times(2)).findByTransactionTypeAndStatusInAndUpdatedAtBeforeOrderByUpdatedAtAsc(
                any(), any(), cutoff.capture(), any());
        assertThat(cutoff.getAllValues().get(0)).isBetween(before.minusMinutes(7).minusSeconds(5), before.minusMinutes(7).plusSeconds(5));
        assertThat(cutoff.getAllValues().get(1)).isBetween(before.minusMinutes(90).minusSeconds(5), before.minusMinutes(90).plusSeconds(5));
    }
}
