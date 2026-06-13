package com.vaultpay.transaction.service;

import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.InsufficientFundsException;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.transaction.dto.request.TransferRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.impl.TransferServiceImpl;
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
import java.util.List;
import java.util.Optional;

import static com.vaultpay.transaction.service.TransactionTestFixtures.buildLedgerAccount;
import static com.vaultpay.transaction.service.TransactionTestFixtures.buildWallet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("TransferService Tests")
class TransferServiceTest {

    private static final Long USER_ID = 1L;

    @Mock private TransactionRepository transactionRepository;
    @Mock private WalletRepository walletRepository;
    @Mock private LedgerAccountRepository ledgerAccountRepository;
    @Mock private LedgerService ledgerService;
    @Mock private UserService userService;
    @Mock private TransactionThrottleService throttleService;
    @Mock private FraudDetectionService fraudDetectionService;
    @Mock private TransactionLockService lockService;
    @Mock private WalletCacheEvictionService walletCacheEvictionService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditService auditService;
    @Mock private TransactionSupport transactionSupport;

    @InjectMocks
    private TransferServiceImpl transferService;

    @Nested
    @DisplayName("transfer")
    class Transfer {

        @Test
        @DisplayName("should complete transfer successfully")
        void shouldCompleteTransfer() {
            TransferRequest request = new TransferRequest("9999999999", BigDecimal.valueOf(1000), "Test", "1234", "idem-1");
            User user = User.builder().id(USER_ID).build();
            Wallet source = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user, BigDecimal.valueOf(5000));
            Wallet dest = buildWallet(2L, "9999999999", WalletStatus.ACTIVE, User.builder().id(2L).build(), BigDecimal.ZERO);
            LedgerAccount srcLedger = buildLedgerAccount(10L, source);
            LedgerAccount destLedger = buildLedgerAccount(20L, dest);

            when(transactionSupport.findExistingByIdempotencyKey("idem-1")).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(source));
            when(walletRepository.findByWalletNumber("9999999999")).thenReturn(Optional.of(dest));
            when(throttleService.checkAndMark(eq(USER_ID), any(), eq("9999999999"))).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 1L)).thenReturn(true);
            when(walletRepository.findByIdWithLock(1L)).thenReturn(Optional.of(source));
            when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.of(srcLedger));
            when(ledgerAccountRepository.findByWalletId(2L)).thenReturn(Optional.of(destLedger));
            when(ledgerService.createTransferEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("TRF-123").description("Transfer").build());
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> {
                Transaction txn = inv.getArgument(0);
                txn.setId(100L);
                return txn;
            });

            TransactionResponse response = transferService.transfer(USER_ID, request);

            assertThat(response.transactionType()).isEqualTo("TRANSFER");
            assertThat(response.status()).isEqualTo("COMPLETED");
            verify(lockService).releaseLock(USER_ID, 1L);
        }

        @Test
        @DisplayName("should return existing transaction for duplicate idempotency key")
        void shouldReturnExistingForDuplicateIdempotencyKey() {
            Transaction existing = Transaction.builder()
                    .id(1L).reference("TRF-EXIST").transactionType(TransactionType.TRANSFER)
                    .status(TransactionStatus.COMPLETED).amount(BigDecimal.valueOf(1000)).currency("NGN")
                    .build();
            when(transactionSupport.findExistingByIdempotencyKey("idem-dup")).thenReturn(Optional.of(existing));

            TransferRequest request = new TransferRequest("9999999999", BigDecimal.valueOf(1000), "Test", "1234", "idem-dup");
            TransactionResponse response = transferService.transfer(USER_ID, request);

            assertThat(response.reference()).isEqualTo("TRF-EXIST");
            verifyNoInteractions(throttleService, lockService);
        }

        @Test
        @DisplayName("should reject invalid PIN")
        void shouldRejectInvalidPin() {
            when(transactionSupport.findExistingByIdempotencyKey(any())).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "wrong")).thenReturn(false);

            TransferRequest request = new TransferRequest("9999999999", BigDecimal.valueOf(1000), "Test", "wrong", "idem-2");

            assertThatThrownBy(() -> transferService.transfer(USER_ID, request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Invalid transaction PIN");
        }

        @Test
        @DisplayName("should release lock even when an exception occurs mid-transfer")
        void shouldReleaseLockOnException() {
            TransferRequest request = new TransferRequest("9999999999", BigDecimal.valueOf(1000), "Test", "1234", null);
            User user = User.builder().id(USER_ID).build();
            Wallet source = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user, BigDecimal.valueOf(5000));
            Wallet dest = buildWallet(2L, "9999999999", WalletStatus.ACTIVE, User.builder().id(2L).build(), BigDecimal.ZERO);

            when(transactionSupport.findExistingByIdempotencyKey(any())).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(source));
            when(walletRepository.findByWalletNumber("9999999999")).thenReturn(Optional.of(dest));
            when(throttleService.checkAndMark(eq(USER_ID), any(), eq("9999999999"))).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 1L)).thenReturn(true);
            when(walletRepository.findByIdWithLock(1L)).thenReturn(Optional.of(source));
            when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.of(buildLedgerAccount(10L, source)));
            when(ledgerAccountRepository.findByWalletId(2L))
                    .thenThrow(new RuntimeException("Simulated DB failure"));

            assertThatThrownBy(() -> transferService.transfer(USER_ID, request))
                    .isInstanceOf(RuntimeException.class);

            verify(lockService).releaseLock(USER_ID, 1L);
        }

        @Test
        @DisplayName("should reject transfer with insufficient funds")
        void shouldRejectInsufficientFunds() {
            TransferRequest request = new TransferRequest("9999999999", BigDecimal.valueOf(10000), "Test", "1234", null);
            User user = User.builder().id(USER_ID).build();
            Wallet source = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user, BigDecimal.valueOf(100));
            Wallet dest = buildWallet(2L, "9999999999", WalletStatus.ACTIVE, User.builder().id(2L).build(), BigDecimal.ZERO);

            when(transactionSupport.findExistingByIdempotencyKey(any())).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(source));
            when(walletRepository.findByWalletNumber("9999999999")).thenReturn(Optional.of(dest));
            when(throttleService.checkAndMark(eq(USER_ID), any(), eq("9999999999"))).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 1L)).thenReturn(true);
            when(walletRepository.findByIdWithLock(1L)).thenReturn(Optional.of(source));
            when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.of(buildLedgerAccount(10L, source)));
            when(ledgerAccountRepository.findByWalletId(2L)).thenReturn(Optional.of(buildLedgerAccount(20L, dest)));

            assertThatThrownBy(() -> transferService.transfer(USER_ID, request))
                    .isInstanceOf(InsufficientFundsException.class);
            verify(lockService).releaseLock(USER_ID, 1L);
        }

        @Test
        @DisplayName("should reject when lock cannot be acquired")
        void shouldRejectWhenLockUnavailable() {
            TransferRequest request = new TransferRequest("9999999999", BigDecimal.valueOf(1000), "Test", "1234", null);
            User user = User.builder().id(USER_ID).build();
            Wallet source = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user, BigDecimal.valueOf(5000));
            Wallet dest = buildWallet(2L, "9999999999", WalletStatus.ACTIVE, User.builder().id(2L).build(), BigDecimal.ZERO);

            when(transactionSupport.findExistingByIdempotencyKey(any())).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(source));
            when(walletRepository.findByWalletNumber("9999999999")).thenReturn(Optional.of(dest));
            when(throttleService.checkAndMark(eq(USER_ID), any(), eq("9999999999"))).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 1L)).thenReturn(false);

            assertThatThrownBy(() -> transferService.transfer(USER_ID, request))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.TRANSACTION_IN_PROGRESS));
        }
    }
}
