package com.vaultpay.transaction.service;

import com.vaultpay.common.audit.AuditService;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.paystack.PaystackOutboundService;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.impl.WithdrawalServiceImpl;
import com.vaultpay.transaction.service.impl.WithdrawalTransactionWriter;
import com.vaultpay.user.entity.User;
import com.vaultpay.user.service.UserService;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.Currency;
import com.vaultpay.wallet.enums.WalletStatus;
import org.junit.jupiter.api.DisplayName;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Withdrawal completion when our local state is behind the gateway")
class WithdrawalLateSuccessTest {

    @Mock private TransactionRepository transactionRepository;
    @Mock private UserService userService;
    @Mock private TransactionLockService lockService;
    @Mock private PaystackOutboundService paystackOutboundService;
    @Mock private WithdrawalTransactionWriter withdrawalTransactionWriter;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditService auditService;

    @InjectMocks private WithdrawalServiceImpl withdrawalService;

    private Transaction withdrawal(TransactionStatus status) {
        Wallet wallet = Wallet.builder().id(1L).walletNumber("1111111111").currency(Currency.NGN)
                .status(WalletStatus.ACTIVE).user(User.builder().id(1L).build()).build();
        return Transaction.builder().id(10L).reference("WTH-1").transactionType(TransactionType.WITHDRAWAL)
                .status(status).amount(BigDecimal.valueOf(5000)).currency("NGN").sourceWallet(wallet).build();
    }

    @Test
    @DisplayName("transfer.success after a lost gateway response settles the withdrawal instead of leaving it for auto-refund")
    void externalFailedThenSuccessIsSettled() {
        Transaction txn = withdrawal(TransactionStatus.EXTERNAL_FAILED);
        when(transactionRepository.findByReference("WTH-1")).thenReturn(Optional.of(txn));
        when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

        var response = withdrawalService.completeWithdrawal("WTH-1");

        verify(withdrawalTransactionWriter).settleWithdrawal("WTH-1");
        assertThat(txn.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        assertThat(response.status()).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("PROCESSING and PENDING_EXTERNAL still settle on success")
    void normalStatesStillSettle() {
        for (TransactionStatus status : new TransactionStatus[]{TransactionStatus.PROCESSING, TransactionStatus.PENDING_EXTERNAL}) {
            Transaction txn = withdrawal(status);
            when(transactionRepository.findByReference("WTH-1")).thenReturn(Optional.of(txn));
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

            withdrawalService.completeWithdrawal("WTH-1");

            assertThat(txn.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        }
    }

    @Test
    @DisplayName("an already COMPLETED withdrawal is not settled twice (duplicate webhook)")
    void duplicateSuccessIsIdempotent() {
        Transaction txn = withdrawal(TransactionStatus.COMPLETED);
        when(transactionRepository.findByReference("WTH-1")).thenReturn(Optional.of(txn));

        withdrawalService.completeWithdrawal("WTH-1");

        verify(withdrawalTransactionWriter, never()).settleWithdrawal(anyString());
    }

    @Test
    @DisplayName("a withdrawal that was already refunded is left alone")
    void reversedIsIgnored() {
        Transaction txn = withdrawal(TransactionStatus.REVERSED);
        when(transactionRepository.findByReference("WTH-1")).thenReturn(Optional.of(txn));

        withdrawalService.completeWithdrawal("WTH-1");

        verify(withdrawalTransactionWriter, never()).settleWithdrawal(anyString());
        assertThat(txn.getStatus()).isEqualTo(TransactionStatus.REVERSED);
    }
}
