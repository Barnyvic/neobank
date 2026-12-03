package com.vaultpay.transaction.service.impl;

import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.transaction.dto.response.AccountStatementResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.StatementExportFormat;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.enums.TransactionType;
import com.vaultpay.transaction.export.StatementPdfExporter;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.user.entity.User;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.Currency;
import com.vaultpay.wallet.enums.WalletStatus;
import com.vaultpay.wallet.repository.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Account statement fixes")
class StatementFixesTest {

    private static final Long USER_ID = 1L;
    private static final Long WALLET_ID = 5L;
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 1, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 1, 31, 23, 59);

    @Mock private WalletRepository walletRepository;
    @Mock private LedgerAccountRepository ledgerAccountRepository;
    @Mock private TransactionRepository transactionRepository;
    @Mock private StatementPdfExporter pdfExporter;

    private AccountStatementServiceImpl service;
    private Wallet wallet;

    @BeforeEach
    void setUp() {
        service = new AccountStatementServiceImpl(walletRepository, ledgerAccountRepository, transactionRepository, pdfExporter);
        User user = User.builder().id(USER_ID).firstName("Ada").lastName("Obi").build();
        wallet = Wallet.builder().id(WALLET_ID).walletNumber("1234567890").currency(Currency.NGN)
                .status(WalletStatus.ACTIVE).user(user).build();
        org.mockito.Mockito.lenient().when(walletRepository.findById(WALLET_ID)).thenReturn(Optional.of(wallet));
    }

    private void ledgerBalance(String balance) {
        when(ledgerAccountRepository.findByWalletId(WALLET_ID)).thenReturn(Optional.of(LedgerAccount.builder()
                .id(50L).accountType(AccountType.LIABILITY).wallet(wallet).balance(new BigDecimal(balance)).build()));
    }

    private Transaction deposit(long id, String amount, LocalDateTime at) {
        Transaction t = Transaction.builder().id(id).reference("FND-" + id).transactionType(TransactionType.DEPOSIT)
                .status(TransactionStatus.COMPLETED).amount(new BigDecimal(amount)).currency("NGN")
                .description("deposit").destWallet(wallet).build();
        t.setCreatedAt(at);
        return t;
    }

    private Transaction withdrawal(long id, String amount, TransactionStatus status, LocalDateTime at) {
        Transaction t = Transaction.builder().id(id).reference("WTH-" + id).transactionType(TransactionType.WITHDRAWAL)
                .status(status).amount(new BigDecimal(amount)).currency("NGN")
                .description("withdrawal").sourceWallet(wallet).build();
        t.setCreatedAt(at);
        return t;
    }

    // ---------------- closing balance as of the period end ----------------
    @Test
    @DisplayName("a historical statement closes at the period end, not at today's balance")
    void closingBalanceIsAsOfPeriodEnd() {
        // Today's balance is 1500. After the period ended the wallet received another 500.
        ledgerBalance("1500.00");
        Transaction inPeriod = deposit(1, "1000.00", FROM.plusDays(3));
        Transaction afterPeriod = deposit(2, "500.00", TO.plusDays(10));
        when(transactionRepository.findStatementTransactions(eq(WALLET_ID), eq(FROM), eq(TO))).thenReturn(List.of(inPeriod));
        when(transactionRepository.findStatementTransactions(eq(WALLET_ID), eq(TO.plusNanos(1_000)), any()))
                .thenReturn(List.of(afterPeriod));

        AccountStatementResponse statement = service.generateStatement(WALLET_ID, USER_ID, FROM, TO);

        assertThat(statement.closingBalance()).isEqualByComparingTo("1000.00");
        assertThat(statement.openingBalance()).isEqualByComparingTo("0.00");
        assertThat(statement.lines().get(0).balance()).isEqualByComparingTo("1000.00");
    }

    @Test
    @DisplayName("a current-period statement still closes at the live ledger balance")
    void currentPeriodUsesLedgerBalance() {
        ledgerBalance("1000.00");
        when(transactionRepository.findStatementTransactions(eq(WALLET_ID), eq(FROM), eq(TO)))
                .thenReturn(List.of(deposit(1, "1000.00", FROM.plusDays(1))));
        when(transactionRepository.findStatementTransactions(eq(WALLET_ID), eq(TO.plusNanos(1_000)), any()))
                .thenReturn(List.of());

        AccountStatementResponse statement = service.generateStatement(WALLET_ID, USER_ID, FROM, TO);

        assertThat(statement.closingBalance()).isEqualByComparingTo("1000.00");
        assertThat(statement.openingBalance()).isEqualByComparingTo("0.00");
    }

    // ---------------- payouts that failed at the gateway ----------------
    @Test
    @DisplayName("a payout that failed externally (money still held) is part of the statement, so opening balance is right")
    void externalFailedWithdrawalIsIncluded() {
        // Wallet: opened with 1000, then a 300 withdrawal debited it and failed at the gateway (not refunded yet).
        ledgerBalance("700.00");
        Transaction failed = withdrawal(3, "300.00", TransactionStatus.EXTERNAL_FAILED, FROM.plusDays(2));
        when(transactionRepository.findStatementTransactions(eq(WALLET_ID), eq(FROM), eq(TO))).thenReturn(List.of(failed));
        when(transactionRepository.findStatementTransactions(eq(WALLET_ID), eq(TO.plusNanos(1_000)), any()))
                .thenReturn(List.of());

        AccountStatementResponse statement = service.generateStatement(WALLET_ID, USER_ID, FROM, TO);

        assertThat(statement.lines()).hasSize(1);
        assertThat(statement.openingBalance()).isEqualByComparingTo("1000.00");
        assertThat(statement.closingBalance()).isEqualByComparingTo("700.00");
    }

    @Test
    @DisplayName("a failed deposit never touched the ledger and stays out of the statement")
    void failedDepositIsExcluded() {
        ledgerBalance("0.00");
        Transaction failedDeposit = deposit(4, "200.00", FROM.plusDays(1));
        failedDeposit.setStatus(TransactionStatus.FAILED);
        when(transactionRepository.findStatementTransactions(eq(WALLET_ID), eq(FROM), eq(TO))).thenReturn(List.of(failedDeposit));

        AccountStatementResponse statement = service.generateStatement(WALLET_ID, USER_ID, FROM, TO);

        assertThat(statement.lines()).isEmpty();
        assertThat(statement.openingBalance()).isEqualByComparingTo("0.00");
    }

    // ---------------- CSV formula injection ----------------
    @Test
    @DisplayName("spreadsheet formulas in descriptions are neutralised")
    void csvFormulaIsNeutralised() {
        assertThat(AccountStatementServiceImpl.escapeCsv("=HYPERLINK(\"http://evil\",\"x\")"))
                .startsWith("\"'=HYPERLINK(");
        assertThat(AccountStatementServiceImpl.escapeCsv("+1+1")).isEqualTo("'+1+1");
        assertThat(AccountStatementServiceImpl.escapeCsv("-2+3")).isEqualTo("'-2+3");
        assertThat(AccountStatementServiceImpl.escapeCsv("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(AccountStatementServiceImpl.escapeCsv("\tcmd")).isEqualTo("'\tcmd");
    }

    @Test
    @DisplayName("ordinary text, commas, quotes and newlines are still escaped correctly")
    void csvNormalEscaping() {
        assertThat(AccountStatementServiceImpl.escapeCsv(null)).isEmpty();
        assertThat(AccountStatementServiceImpl.escapeCsv("")).isEmpty();
        assertThat(AccountStatementServiceImpl.escapeCsv("Rent for March")).isEqualTo("Rent for March");
        assertThat(AccountStatementServiceImpl.escapeCsv("a,b")).isEqualTo("\"a,b\"");
        assertThat(AccountStatementServiceImpl.escapeCsv("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(AccountStatementServiceImpl.escapeCsv("line1\nline2")).isEqualTo("\"line1\nline2\"");
        assertThat(AccountStatementServiceImpl.escapeCsv("a\rb")).isEqualTo("\"a\rb\"");
        assertThat(AccountStatementServiceImpl.escapeCsv("100 naira = fine")).isEqualTo("100 naira = fine");
    }

    @Test
    @DisplayName("an exported CSV never contains a live formula from a sender-controlled description")
    void exportedCsvHasNoLiveFormula() {
        ledgerBalance("100.00");
        Transaction evil = deposit(9, "100.00", FROM.plusDays(1));
        evil.setDescription("=cmd|' /C calc'!A0");
        when(transactionRepository.findStatementTransactions(eq(WALLET_ID), eq(FROM), eq(TO))).thenReturn(List.of(evil));

        String csv = new String(service.exportStatement(WALLET_ID, USER_ID, FROM, TO, StatementExportFormat.CSV),
                StandardCharsets.UTF_8);

        assertThat(csv).doesNotContain(",=cmd");
        assertThat(csv).contains("'=cmd");
    }
}
