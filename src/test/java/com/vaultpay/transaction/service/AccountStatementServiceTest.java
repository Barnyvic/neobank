package com.vaultpay.transaction.service;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.transaction.dto.response.AccountStatementResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.enums.StatementExportFormat;
import com.vaultpay.transaction.export.StatementPdfExporter;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.service.impl.AccountStatementServiceImpl;
import com.vaultpay.user.entity.User;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.Currency;
import com.vaultpay.wallet.repository.WalletRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AccountStatementService")
class AccountStatementServiceTest {

    @Mock
    private WalletRepository walletRepository;

    @Mock
    private LedgerAccountRepository ledgerAccountRepository;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private StatementPdfExporter statementPdfExporter;

    @InjectMocks
    private AccountStatementServiceImpl accountStatementService;

    @Test
    @DisplayName("should generate statement with opening and closing balances")
    void shouldGenerateStatement() {
        Long userId = 1L;
        Long walletId = 10L;
        LocalDateTime from = LocalDateTime.now().minusDays(7);
        LocalDateTime to = LocalDateTime.now();

        User user = User.builder().id(userId).firstName("John").lastName("Doe").build();
        Wallet wallet = Wallet.builder().id(walletId).walletNumber("1234567890").currency(Currency.NGN).user(user).build();
        LedgerAccount ledgerAccount = LedgerAccount.builder().wallet(wallet).balance(new BigDecimal("7000")).build();

        Wallet destWallet = Wallet.builder().id(99L).walletNumber("9999999999").build();
        Transaction transfer = Transaction.builder()
                .reference("TRF-1")
                .transactionType(TransactionType.TRANSFER)
                .status(TransactionStatus.COMPLETED)
                .amount(new BigDecimal("2000"))
                .description("Transfer out")
                .sourceWallet(wallet)
                .destWallet(destWallet)
                .build();
        transfer.setCreatedAt(from.plusDays(1));

        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet));
        when(ledgerAccountRepository.findByWalletId(walletId)).thenReturn(Optional.of(ledgerAccount));
        when(transactionRepository.findStatementTransactions(walletId, from, to)).thenReturn(List.of(transfer));

        AccountStatementResponse statement = accountStatementService.generateStatement(walletId, userId, from, to);

        assertThat(statement.accountHolderName()).isEqualTo("John Doe");
        assertThat(statement.openingBalance()).isEqualByComparingTo("9000");
        assertThat(statement.closingBalance()).isEqualByComparingTo("7000");
        assertThat(statement.lines()).hasSize(1);
        assertThat(statement.lines().get(0).debit()).isEqualByComparingTo("2000");
    }

    @Test
    @DisplayName("should export CSV with header row")
    void shouldExportCsv() {
        Long userId = 1L;
        Long walletId = 10L;
        LocalDateTime from = LocalDateTime.now().minusDays(1);
        LocalDateTime to = LocalDateTime.now();

        User user = User.builder().id(userId).firstName("John").lastName("Doe").build();
        Wallet wallet = Wallet.builder().id(walletId).walletNumber("1234567890").currency(Currency.NGN).user(user).build();
        LedgerAccount ledgerAccount = LedgerAccount.builder().wallet(wallet).balance(BigDecimal.ZERO).build();

        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet));
        when(ledgerAccountRepository.findByWalletId(walletId)).thenReturn(Optional.of(ledgerAccount));
        when(transactionRepository.findStatementTransactions(walletId, from, to)).thenReturn(List.of());

        byte[] csvBytes = accountStatementService.exportStatement(walletId, userId, from, to, StatementExportFormat.CSV);
        String csv = new String(csvBytes, java.nio.charset.StandardCharsets.UTF_8);

        assertThat(csv).contains("Account Holder,Wallet Number,Currency,Period Start,Period End,Opening Balance,Closing Balance");
        assertThat(csv).contains("John Doe");
        assertThat(csv).contains("Date,Reference,Type,Status,Description,Debit,Credit,Balance");
    }

    @Test
    @DisplayName("should export PDF bytes")
    void shouldExportPdf() {
        Long userId = 1L;
        Long walletId = 10L;
        LocalDateTime from = LocalDateTime.now().minusDays(1);
        LocalDateTime to = LocalDateTime.now();

        User user = User.builder().id(userId).firstName("John").lastName("Doe").build();
        Wallet wallet = Wallet.builder().id(walletId).walletNumber("1234567890").currency(Currency.NGN).user(user).build();
        LedgerAccount ledgerAccount = LedgerAccount.builder().wallet(wallet).balance(BigDecimal.ZERO).build();

        when(walletRepository.findById(walletId)).thenReturn(Optional.of(wallet));
        when(ledgerAccountRepository.findByWalletId(walletId)).thenReturn(Optional.of(ledgerAccount));
        when(transactionRepository.findStatementTransactions(walletId, from, to)).thenReturn(List.of());
        when(statementPdfExporter.export(org.mockito.ArgumentMatchers.any())).thenReturn(new byte[]{1, 2, 3});

        byte[] pdf = accountStatementService.exportStatement(walletId, userId, from, to, StatementExportFormat.PDF);

        assertThat(pdf).containsExactly(1, 2, 3);
    }
}
