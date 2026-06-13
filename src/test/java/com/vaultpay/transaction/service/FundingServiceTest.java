package com.vaultpay.transaction.service;

import com.vaultpay.common.audit.AuditService;
import com.vaultpay.fraud.service.FraudDetectionService;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import com.vaultpay.transaction.dto.request.FundWalletRequest;
import com.vaultpay.transaction.dto.response.TransactionResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.paystack.PaystackOutboundService;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.impl.FundingServiceImpl;
import com.vaultpay.transaction.service.impl.FundingTransactionWriter;
import com.vaultpay.transaction.support.TransactionSupport;
import com.vaultpay.user.entity.User;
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
@DisplayName("FundingService Tests")
class FundingServiceTest {

    private static final Long USER_ID = 1L;

    @Mock private TransactionRepository transactionRepository;
    @Mock private WalletRepository walletRepository;
    @Mock private LedgerAccountRepository ledgerAccountRepository;
    @Mock private LedgerService ledgerService;
    @Mock private PaystackOutboundService paystackOutboundService;
    @Mock private FundingTransactionWriter fundingTransactionWriter;
    @Mock private FraudDetectionService fraudDetectionService;
    @Mock private WalletCacheEvictionService walletCacheEvictionService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditService auditService;
    @Mock private TransactionSupport transactionSupport;

    @InjectMocks
    private FundingServiceImpl fundingService;

    @Nested
    @DisplayName("initiateFunding")
    class InitiateFunding {

        @Test
        @DisplayName("should create pending funding transaction and return Paystack auth URL")
        void shouldInitiateFunding() {
            User user = User.builder().id(USER_ID).email("test@example.com").build();
            Wallet wallet = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user);
            FundWalletRequest request = new FundWalletRequest(1L, BigDecimal.valueOf(5000), "idem-fund-1");
            Transaction transaction = Transaction.builder()
                    .id(200L).reference("FND-123").transactionType(TransactionType.DEPOSIT)
                    .status(TransactionStatus.PENDING).amount(BigDecimal.valueOf(5000))
                    .currency("NGN").destWallet(wallet).build();
            FundingTransactionWriter.PendingFunding pending = new FundingTransactionWriter.PendingFunding(
                    transaction, "test@example.com", BigDecimal.valueOf(500000), "NGN");

            when(fundingTransactionWriter.findExistingResponse("idem-fund-1")).thenReturn(Optional.empty());
            when(fundingTransactionWriter.createPendingFunding(USER_ID, request)).thenReturn(pending);
            when(paystackOutboundService.initializeFunding(pending))
                    .thenReturn("https://paystack.com/pay/abc123");

            TransactionResponse response = fundingService.initiateFunding(USER_ID, request);

            assertThat(response.transactionType()).isEqualTo("DEPOSIT");
            assertThat(response.status()).isEqualTo("PENDING");
            assertThat(response.paystackAuthorizationUrl()).isEqualTo("https://paystack.com/pay/abc123");
            verify(paystackOutboundService).initializeFunding(pending);
            verify(fundingTransactionWriter, never()).markFundingFailed(any(), any());
        }
    }

    @Nested
    @DisplayName("completeFunding")
    class CompleteFunding {

        @Test
        @DisplayName("should complete funding and update wallet balance")
        void shouldCompleteFunding() {
            User user = User.builder().id(USER_ID).build();
            Wallet wallet = buildWallet(1L, "1111111111", WalletStatus.ACTIVE, user);
            LedgerAccount userAccount = buildLedgerAccount(10L, wallet, BigDecimal.valueOf(1000));
            LedgerAccount paystackAccount = LedgerAccount.builder().id(20L)
                    .accountName("PAYSTACK_LIABILITY").accountType(AccountType.LIABILITY).build();
            LedgerAccount fundingSuspense = LedgerAccount.builder().id(21L)
                    .accountName("FUNDING_SUSPENSE").accountType(AccountType.LIABILITY).build();

            Transaction pendingTxn = Transaction.builder()
                    .id(200L).reference("FND-123").transactionType(TransactionType.DEPOSIT)
                    .status(TransactionStatus.PENDING).amount(BigDecimal.valueOf(5000))
                    .currency("NGN").destWallet(wallet).build();

            when(transactionRepository.findByReference("FND-123")).thenReturn(Optional.of(pendingTxn));
            when(walletRepository.findByIdWithLock(1L)).thenReturn(Optional.of(wallet));
            when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.of(userAccount));
            when(ledgerService.getOrCreateSystemAccount("PAYSTACK_LIABILITY")).thenReturn(paystackAccount);
            when(ledgerService.getOrCreateSystemAccount("FUNDING_SUSPENSE")).thenReturn(fundingSuspense);
            when(ledgerService.createFundingReceiveEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("FND-123-RCV").description("Received").build());
            when(ledgerService.createFundingReleaseEntry(any(), any(), any(), anyString(), anyString()))
                    .thenReturn(JournalEntry.builder().reference("FND-123-REL").description("Released").build());
            when(transactionSupport.toJson(any())).thenReturn("{}");
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

            TransactionResponse response = fundingService.completeFunding("FND-123", "psk-ref-1");

            assertThat(response.status()).isEqualTo("COMPLETED");
            verify(eventPublisher).publishEvent(any());
        }

        @Test
        @DisplayName("should return existing result if already completed")
        void shouldReturnIfAlreadyCompleted() {
            Transaction completedTxn = Transaction.builder()
                    .id(200L).reference("FND-123").transactionType(TransactionType.DEPOSIT)
                    .status(TransactionStatus.COMPLETED).amount(BigDecimal.valueOf(5000))
                    .currency("NGN").build();

            when(transactionRepository.findByReference("FND-123")).thenReturn(Optional.of(completedTxn));

            TransactionResponse response = fundingService.completeFunding("FND-123", "psk-ref");

            assertThat(response.status()).isEqualTo("COMPLETED");
            verify(walletRepository, never()).findByIdWithLock(any());
        }
    }

    @Nested
    @DisplayName("failFunding")
    class FailFunding {

        @Test
        @DisplayName("should mark PENDING funding as FAILED")
        void shouldMarkPendingAsFailed() {
            Transaction txn = Transaction.builder()
                    .id(400L).reference("FND-FAIL").transactionType(TransactionType.DEPOSIT)
                    .status(TransactionStatus.PENDING).amount(BigDecimal.valueOf(10000))
                    .currency("NGN").build();

            when(transactionRepository.findByReference("FND-FAIL")).thenReturn(Optional.of(txn));
            when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

            fundingService.failFunding("FND-FAIL");

            assertThat(txn.getStatus()).isEqualTo(TransactionStatus.FAILED);
        }

        @Test
        @DisplayName("should ignore charge.failed for non-PENDING transaction")
        void shouldIgnoreForNonPending() {
            Transaction txn = Transaction.builder()
                    .id(400L).reference("FND-FAIL").transactionType(TransactionType.DEPOSIT)
                    .status(TransactionStatus.COMPLETED).amount(BigDecimal.valueOf(10000))
                    .currency("NGN").build();

            when(transactionRepository.findByReference("FND-FAIL")).thenReturn(Optional.of(txn));

            fundingService.failFunding("FND-FAIL");

            assertThat(txn.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
            verify(transactionRepository, never()).save(any());
        }
    }
}
