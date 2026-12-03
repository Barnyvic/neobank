package com.vaultpay.transaction.service;

import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.transaction.dto.request.TransferRequest;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.paystack.PaystackOutboundService;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.impl.FundingServiceImpl;
import com.vaultpay.transaction.service.impl.FundingTransactionWriter;
import com.vaultpay.transaction.service.impl.RefundServiceImpl;
import com.vaultpay.transaction.service.impl.TransferServiceImpl;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.user.entity.User;
import com.vaultpay.user.service.UserService;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.Currency;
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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Payment flow fixes")
class PaymentFlowFixesTest {

    private static final Long USER_ID = 1L;

    // ---------------- shared mocks ----------------
    @Mock private TransactionRepository transactionRepository;
    @Mock private WalletRepository walletRepository;
    @Mock private LedgerAccountRepository ledgerAccountRepository;
    @Mock private LedgerService ledgerService;
    @Mock private WalletCacheEvictionService walletCacheEvictionService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditService auditService;
    @Mock private TransactionSupport transactionSupport;
    @Mock private UserService userService;
    @Mock private TransactionThrottleService throttleService;
    @Mock private FraudDetectionService fraudDetectionService;
    @Mock private TransactionLockService lockService;
    @Mock private PaystackOutboundService paystackOutboundService;
    @Mock private FundingTransactionWriter fundingTransactionWriter;

    @InjectMocks private RefundServiceImpl refundService;
    @InjectMocks private TransferServiceImpl transferService;
    @InjectMocks private FundingServiceImpl fundingService;

    private static Wallet wallet(Long id, String number, Currency currency, Long userId) {
        return Wallet.builder().id(id).walletNumber(number).currency(currency)
                .status(WalletStatus.ACTIVE).user(User.builder().id(userId).build()).build();
    }

    // ---------------- refunds ----------------
    @Nested
    @DisplayName("reverseTransaction")
    class Reversal {

        private Transaction withdrawal(TransactionStatus status, Wallet wallet) {
            return Transaction.builder().id(100L).reference("WTH-1").transactionType(TransactionType.WITHDRAWAL)
                    .status(status).amount(BigDecimal.valueOf(5000)).currency("NGN").sourceWallet(wallet).build();
        }

        private void stubLedger(Wallet wallet, Transaction original) {
            LedgerAccount user = LedgerAccount.builder().id(10L).accountName("WALLET:1").accountType(AccountType.LIABILITY).wallet(wallet).build();
            LedgerAccount suspense = LedgerAccount.builder().id(21L).accountName("WITHDRAWAL_SUSPENSE").accountType(AccountType.LIABILITY).build();
            when(transactionRepository.findByReference("WTH-1")).thenReturn(Optional.of(original));
            when(walletRepository.findByIdWithLock(wallet.getId())).thenReturn(Optional.of(wallet));
            when(ledgerAccountRepository.findByWalletId(wallet.getId())).thenReturn(Optional.of(user));
            when(ledgerService.getOrCreateSystemAccount("WITHDRAWAL_SUSPENSE")).thenReturn(suspense);
            when(ledgerService.createWithdrawalReleaseEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("REV").description("rev").build());
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));
        }

        @Test
        @DisplayName("a payout stuck in PROCESSING that then fails is refunded")
        void processingWithdrawalIsReversible() {
            Wallet w = wallet(1L, "1111111111", Currency.NGN, USER_ID);
            Transaction original = withdrawal(TransactionStatus.PROCESSING, w);
            stubLedger(w, original);

            refundService.reverseTransaction("WTH-1");

            assertThat(original.getStatus()).isEqualTo(TransactionStatus.REVERSED);
            verify(ledgerService, never()).createWithdrawalUnsettleEntry(any(), any(), any(), anyString(), anyString());
        }

        @Test
        @DisplayName("a payout reversed by the gateway after success undoes the settlement, then refunds")
        void settledWithdrawalIsUnsettledThenRefunded() {
            Wallet w = wallet(1L, "1111111111", Currency.NGN, USER_ID);
            Transaction original = withdrawal(TransactionStatus.COMPLETED, w);
            stubLedger(w, original);
            LedgerAccount paystack = LedgerAccount.builder().id(20L).accountName("PAYSTACK_LIABILITY")
                    .accountType(AccountType.LIABILITY).build();
            when(ledgerService.getOrCreateSystemAccount("PAYSTACK_LIABILITY")).thenReturn(paystack);

            refundService.reverseTransaction("WTH-1");

            verify(ledgerService).createWithdrawalUnsettleEntry(
                    any(), eq(paystack), eq(BigDecimal.valueOf(5000)), eq("WTH-1-UNSTL"), anyString());
            verify(ledgerService).createWithdrawalReleaseEntry(any(), any(), eq(BigDecimal.valueOf(5000)), anyString(), anyString());
            assertThat(original.getStatus()).isEqualTo(TransactionStatus.REVERSED);
        }

        @Test
        @DisplayName("a completed deposit can never be reversed through the payout path")
        void completedDepositIsNotReversible() {
            Transaction deposit = Transaction.builder().id(7L).reference("FND-1").transactionType(TransactionType.DEPOSIT)
                    .status(TransactionStatus.COMPLETED).amount(BigDecimal.valueOf(100)).currency("NGN").build();
            when(transactionRepository.findByReference("FND-1")).thenReturn(Optional.of(deposit));

            assertThatThrownBy(() -> refundService.reverseTransaction("FND-1"))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("cannot be reversed");
            verify(ledgerService, never()).createWithdrawalReleaseEntry(any(), any(), any(), anyString(), anyString());
        }

        @Test
        @DisplayName("a completed transfer is not reversible either")
        void completedTransferIsNotReversible() {
            Transaction transfer = Transaction.builder().id(8L).reference("TRF-1").transactionType(TransactionType.TRANSFER)
                    .status(TransactionStatus.COMPLETED).amount(BigDecimal.valueOf(100)).currency("NGN").build();
            when(transactionRepository.findByReference("TRF-1")).thenReturn(Optional.of(transfer));

            assertThatThrownBy(() -> refundService.reverseTransaction("TRF-1"))
                    .isInstanceOf(BusinessException.class);
        }
    }

    // ---------------- transfers ----------------
    @Nested
    @DisplayName("transfer currency handling")
    class TransferCurrency {

        private void commonStubs(Wallet dest) {
            when(transactionSupport.findExistingByIdempotencyKey(any())).thenReturn(Optional.empty());
            when(userService.verifyTransactionPin(USER_ID, "1234")).thenReturn(true);
            when(walletRepository.findByWalletNumber(dest.getWalletNumber())).thenReturn(Optional.of(dest));
        }

        @Test
        @DisplayName("sends from the sender's wallet in the recipient's currency, not simply the first wallet")
        void usesMatchingCurrencyWallet() {
            Wallet usd = wallet(1L, "1111111111", Currency.USD, USER_ID);
            Wallet ngn = wallet(2L, "2222222222", Currency.NGN, USER_ID);
            Wallet dest = wallet(3L, "9999999999", Currency.NGN, 2L);
            LedgerAccount srcLedger = buildLedgerAccount(20L, ngn, BigDecimal.valueOf(5000));
            LedgerAccount destLedger = buildLedgerAccount(30L, dest, BigDecimal.ZERO);

            commonStubs(dest);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(usd, ngn));
            when(throttleService.checkAndMark(eq(USER_ID), any(), anyString())).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 2L)).thenReturn(true);
            when(walletRepository.findByIdWithLock(2L)).thenReturn(Optional.of(ngn));
            when(ledgerAccountRepository.findByWalletId(2L)).thenReturn(Optional.of(srcLedger));
            when(ledgerAccountRepository.findByWalletId(3L)).thenReturn(Optional.of(destLedger));
            when(ledgerService.createTransferEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("TRF").description("t").build());
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> {
                Transaction t = inv.getArgument(0);
                t.setId(1L);
                return t;
            });

            var response = transferService.transfer(USER_ID,
                    new TransferRequest("9999999999", BigDecimal.valueOf(100), null, "1234", null));

            assertThat(response.currency()).isEqualTo("NGN");
            verify(lockService).releaseLock(USER_ID, 2L);
            verify(walletRepository, never()).findByIdWithLock(1L);
        }

        @Test
        @DisplayName("an insufficient-funds failure releases the duplicate-protection window so the user can retry at once")
        void throttleReleasedWhenTransferFails() {
            Wallet ngn = wallet(2L, "2222222222", Currency.NGN, USER_ID);
            Wallet dest = wallet(3L, "9999999999", Currency.NGN, 2L);
            LedgerAccount poor = buildLedgerAccount(20L, ngn, BigDecimal.valueOf(10));
            LedgerAccount destLedger = buildLedgerAccount(30L, dest, BigDecimal.ZERO);

            commonStubs(dest);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(ngn));
            when(throttleService.checkAndMark(eq(USER_ID), any(), anyString())).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 2L)).thenReturn(true);
            when(walletRepository.findByIdWithLock(2L)).thenReturn(Optional.of(ngn));
            when(ledgerAccountRepository.findByWalletId(2L)).thenReturn(Optional.of(poor));
            when(ledgerAccountRepository.findByWalletId(3L)).thenReturn(Optional.of(destLedger));

            assertThatThrownBy(() -> transferService.transfer(USER_ID,
                    new TransferRequest("9999999999", BigDecimal.valueOf(100), null, "1234", null)))
                    .isInstanceOf(com.vaultpay.common.exception.InsufficientFundsException.class);

            verify(throttleService).release(eq(USER_ID), any(), eq("9999999999"));
            verify(lockService).releaseLock(USER_ID, 2L);
        }

        @Test
        @DisplayName("losing the wallet lock also releases the duplicate-protection window")
        void throttleReleasedWhenLockIsBusy() {
            Wallet ngn = wallet(2L, "2222222222", Currency.NGN, USER_ID);
            Wallet dest = wallet(3L, "9999999999", Currency.NGN, 2L);

            commonStubs(dest);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(ngn));
            when(throttleService.checkAndMark(eq(USER_ID), any(), anyString())).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 2L)).thenReturn(false);

            assertThatThrownBy(() -> transferService.transfer(USER_ID,
                    new TransferRequest("9999999999", BigDecimal.valueOf(100), null, "1234", null)))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("in progress");

            verify(throttleService).release(eq(USER_ID), any(), eq("9999999999"));
        }

        @Test
        @DisplayName("a successful transfer keeps the window (that is the duplicate protection)")
        void throttleKeptOnSuccess() {
            Wallet ngn = wallet(2L, "2222222222", Currency.NGN, USER_ID);
            Wallet dest = wallet(3L, "9999999999", Currency.NGN, 2L);
            LedgerAccount src = buildLedgerAccount(20L, ngn, BigDecimal.valueOf(5000));
            LedgerAccount destLedger = buildLedgerAccount(30L, dest, BigDecimal.ZERO);

            commonStubs(dest);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(ngn));
            when(throttleService.checkAndMark(eq(USER_ID), any(), anyString())).thenReturn(true);
            when(lockService.acquireLock(USER_ID, 2L)).thenReturn(true);
            when(walletRepository.findByIdWithLock(2L)).thenReturn(Optional.of(ngn));
            when(ledgerAccountRepository.findByWalletId(2L)).thenReturn(Optional.of(src));
            when(ledgerAccountRepository.findByWalletId(3L)).thenReturn(Optional.of(destLedger));
            when(ledgerService.createTransferEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("TRF").description("t").build());
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> {
                Transaction t = inv.getArgument(0);
                t.setId(1L);
                return t;
            });

            transferService.transfer(USER_ID, new TransferRequest("9999999999", BigDecimal.valueOf(100), null, "1234", null));

            verify(throttleService, never()).release(any(), any(), anyString());
        }

        @Test
        @DisplayName("refuses to transfer when the sender has no wallet in the recipient's currency")
        void rejectsCurrencyMismatch() {
            Wallet usd = wallet(1L, "1111111111", Currency.USD, USER_ID);
            Wallet dest = wallet(3L, "9999999999", Currency.NGN, 2L);

            commonStubs(dest);
            when(walletRepository.findByUserId(USER_ID)).thenReturn(List.of(usd));

            assertThatThrownBy(() -> transferService.transfer(USER_ID,
                    new TransferRequest("9999999999", BigDecimal.valueOf(100), null, "1234", null)))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("NGN wallet");
            verifyNoInteractions(ledgerService);
            verify(lockService, never()).acquireLock(any(), any());
        }
    }

    // ---------------- funding ----------------
    @Nested
    @DisplayName("completeFunding amount verification")
    class FundingVerification {

        private Transaction pending(Wallet wallet) {
            return Transaction.builder().id(200L).reference("FND-1").transactionType(TransactionType.DEPOSIT)
                    .status(TransactionStatus.PENDING).amount(new BigDecimal("5000.00"))
                    .currency("NGN").destWallet(wallet).build();
        }

        @Test
        @DisplayName("an underpaid charge is not credited")
        void amountMismatchIsNotCredited() {
            Wallet w = wallet(1L, "1111111111", Currency.NGN, USER_ID);
            when(transactionRepository.findByReference("FND-1")).thenReturn(Optional.of(pending(w)));

            assertThatThrownBy(() -> fundingService.completeFunding(
                    "FND-1", "psk", new BigDecimal("100"), "NGN"))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("does not match");
            verify(walletRepository, never()).findByIdWithLock(any());
            verifyNoInteractions(ledgerService);
        }

        @Test
        @DisplayName("a currency mismatch is not credited")
        void currencyMismatchIsNotCredited() {
            Wallet w = wallet(1L, "1111111111", Currency.NGN, USER_ID);
            when(transactionRepository.findByReference("FND-1")).thenReturn(Optional.of(pending(w)));

            assertThatThrownBy(() -> fundingService.completeFunding(
                    "FND-1", "psk", new BigDecimal("500000"), "USD"))
                    .isInstanceOf(BusinessException.class);
            verifyNoInteractions(ledgerService);
        }

        @Test
        @DisplayName("the exact amount in kobo and matching currency is credited")
        void exactAmountIsCredited() {
            Wallet w = wallet(1L, "1111111111", Currency.NGN, USER_ID);
            LedgerAccount user = buildLedgerAccount(10L, w, BigDecimal.ZERO);
            LedgerAccount paystack = LedgerAccount.builder().id(20L).accountName("PAYSTACK_LIABILITY").accountType(AccountType.LIABILITY).build();
            LedgerAccount suspense = LedgerAccount.builder().id(21L).accountName("FUNDING_SUSPENSE").accountType(AccountType.LIABILITY).build();
            when(transactionRepository.findByReference("FND-1")).thenReturn(Optional.of(pending(w)));
            when(walletRepository.findByIdWithLock(1L)).thenReturn(Optional.of(w));
            when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.of(user));
            when(ledgerService.getOrCreateSystemAccount("PAYSTACK_LIABILITY")).thenReturn(paystack);
            when(ledgerService.getOrCreateSystemAccount("FUNDING_SUSPENSE")).thenReturn(suspense);
            when(ledgerService.createFundingReleaseEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("r").description("r").build());
            when(transactionSupport.toJson(any())).thenReturn("{}");
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

            var response = fundingService.completeFunding("FND-1", "psk", new BigDecimal("500000"), "ngn");

            assertThat(response.status()).isEqualTo("COMPLETED");
        }
    }
}
