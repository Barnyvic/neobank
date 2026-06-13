package com.vaultpay.transaction.service;

import com.vaultpay.common.audit.AuditService;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.paystack.dto.InitiateTransferResponse;
import com.vaultpay.paystack.dto.TransferRecipientResponse;
import com.vaultpay.paystack.service.PaystackService;
import com.vaultpay.transaction.dto.request.WithdrawRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.retry.WithdrawalRetryQueue;
import com.vaultpay.transaction.service.impl.WithdrawalServiceImpl;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.user.entity.User;
import com.vaultpay.user.service.UserService;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.WalletStatus;
import com.vaultpay.wallet.repository.WalletRepository;
import com.vaultpay.wallet.service.WalletCacheEvictionService;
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

import static com.vaultpay.transaction.service.TransactionTestFixtures.buildLedgerAccount;
import static com.vaultpay.transaction.service.TransactionTestFixtures.buildWallet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("WithdrawalService Tests")
class WithdrawalServiceTest {

    private static final Long USER_ID = 1L;

    @Mock private TransactionRepository transactionRepository;
    @Mock private WalletRepository walletRepository;
    @Mock private LedgerAccountRepository ledgerAccountRepository;
    @Mock private LedgerService ledgerService;
    @Mock private UserService userService;
    @Mock private PaystackService paystackService;
    @Mock private FraudDetectionService fraudDetectionService;
    @Mock private TransactionLockService lockService;
    @Mock private WalletCacheEvictionService walletCacheEvictionService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditService auditService;
    @Mock private WithdrawalRetryQueue withdrawalRetryQueue;
    @Mock private TransactionSupport transactionSupport;

    @InjectMocks
    private WithdrawalServiceImpl withdrawalService;

    @Nested
    @DisplayName("withdraw")
    class Withdraw {

        @Test
        @DisplayName("should debit wallet and call Paystack transfer, setting PROCESSING on success")
        void shouldWithdrawAndCallPaystack() {
            User user = User.builder().id(USER_ID).firstName("John").lastName("Doe").build();
            Wallet wallet = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user);
            LedgerAccount userLedger = buildLedgerAccount(10L, wallet, BigDecimal.valueOf(10000));
            LedgerAccount systemLedger = LedgerAccount.builder().id(20L)
                    .accountName("PAYSTACK_LIABILITY").accountType(AccountType.LIABILITY).build();
            WithdrawRequest request = new WithdrawRequest(1L, BigDecimal.valueOf(5000), "058", "0123456789", "1234", "idem-w1");

            when(transactionSupport.findExistingByIdempotencyKey("idem-w1")).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
            when(lockService.acquireLock(USER_ID, 1L)).thenReturn(true);
            when(walletRepository.findByIdWithLock(1L)).thenReturn(Optional.of(wallet));
            when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.of(userLedger));
            when(ledgerService.getOrCreateSystemAccount("PAYSTACK_LIABILITY")).thenReturn(systemLedger);
            when(ledgerService.createWithdrawalEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("WTH-123").description("Withdrawal").build());
            when(transactionSupport.toJson(any())).thenReturn("{}");
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> {
                Transaction txn = inv.getArgument(0);
                txn.setId(300L);
                return txn;
            });

            TransferRecipientResponse.RecipientData recipientData = new TransferRecipientResponse.RecipientData();
            recipientData.setRecipientCode("RCP_abc");
            TransferRecipientResponse recipientResponse = new TransferRecipientResponse();
            recipientResponse.setStatus(true);
            recipientResponse.setData(recipientData);
            when(paystackService.createTransferRecipient("058", "0123456789", "John Doe")).thenReturn(recipientResponse);

            InitiateTransferResponse transferResponse = new InitiateTransferResponse();
            transferResponse.setStatus(true);
            transferResponse.setData(new InitiateTransferResponse.TransferData());
            when(paystackService.initiateTransfer(eq("RCP_abc"), any(), anyString(), anyString(), eq("NGN")))
                    .thenReturn(transferResponse);

            TransactionResponse response = withdrawalService.withdraw(USER_ID, request);

            assertThat(response.status()).isEqualTo("PROCESSING");
            verify(lockService).releaseLock(USER_ID, 1L);
        }

        @Test
        @DisplayName("should queue Redis retry when Paystack transfer fails")
        void shouldQueueRetryWhenPaystackFails() {
            User user = User.builder().id(USER_ID).firstName("John").lastName("Doe").build();
            Wallet wallet = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user);
            LedgerAccount userLedger = buildLedgerAccount(10L, wallet, BigDecimal.valueOf(10000));
            LedgerAccount systemLedger = LedgerAccount.builder().id(20L)
                    .accountName("PAYSTACK_LIABILITY").accountType(AccountType.LIABILITY).build();
            WithdrawRequest request = new WithdrawRequest(1L, BigDecimal.valueOf(5000), "058", "0123456789", "1234", null);

            when(transactionSupport.findExistingByIdempotencyKey(any())).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(walletRepository.findById(1L)).thenReturn(Optional.of(wallet));
            when(lockService.acquireLock(USER_ID, 1L)).thenReturn(true);
            when(walletRepository.findByIdWithLock(1L)).thenReturn(Optional.of(wallet));
            when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.of(userLedger));
            when(ledgerService.getOrCreateSystemAccount("PAYSTACK_LIABILITY")).thenReturn(systemLedger);
            when(ledgerService.createWithdrawalEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("WTH-456").description("Withdrawal").build());
            when(transactionSupport.toJson(any())).thenReturn("{}");
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> {
                Transaction txn = inv.getArgument(0);
                txn.setId(301L);
                return txn;
            });
            when(paystackService.createTransferRecipient(any(), any(), any()))
                    .thenThrow(new RuntimeException("Paystack unavailable"));

            TransactionResponse response = withdrawalService.withdraw(USER_ID, request);

            assertThat(response.status()).isEqualTo("EXTERNAL_FAILED");
            verify(withdrawalRetryQueue).schedule(any(), any());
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
            verify(transactionRepository, never()).save(any());
            verify(eventPublisher, never()).publishEvent(any());
        }
    }
}
