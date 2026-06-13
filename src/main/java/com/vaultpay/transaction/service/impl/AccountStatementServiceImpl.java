package com.vaultpay.transaction.service.impl;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.transaction.dto.response.AccountStatementResponse;
import com.vaultpay.transaction.dto.response.StatementLineResponse;
import com.vaultpay.transaction.entity.Transaction;
import com.vaultpay.transaction.enums.TransactionStatus;
import com.vaultpay.transaction.repository.TransactionRepository;
import com.vaultpay.transaction.enums.StatementExportFormat;
import com.vaultpay.transaction.export.StatementPdfExporter;
import com.vaultpay.transaction.service.AccountStatementService;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static com.vaultpay.common.util.MoneyUtil.scale;

@Service
@RequiredArgsConstructor
public class AccountStatementServiceImpl implements AccountStatementService {

    private static final DateTimeFormatter CSV_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final Set<TransactionStatus> STATEMENT_STATUSES = EnumSet.of(
            TransactionStatus.COMPLETED,
            TransactionStatus.PROCESSING,
            TransactionStatus.PENDING_EXTERNAL,
            TransactionStatus.REVERSED);

    private final WalletRepository walletRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final TransactionRepository transactionRepository;
    private final StatementPdfExporter statementPdfExporter;

    @Override
    @Transactional(readOnly = true)
    public AccountStatementResponse generateStatement(
            Long walletId, Long userId, LocalDateTime from, LocalDateTime to) {
        validatePeriod(from, to);
        Wallet wallet = loadOwnedWallet(walletId, userId);
        LedgerAccount ledgerAccount = ledgerAccountRepository.findByWalletId(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("LedgerAccount", walletId.toString()));

        List<Transaction> transactions = transactionRepository.findStatementTransactions(walletId, from, to).stream()
                .filter(txn -> STATEMENT_STATUSES.contains(txn.getStatus()))
                .toList();

        BigDecimal closingBalance = scale(ledgerAccount.getBalance());
        BigDecimal netChange = transactions.stream()
                .map(txn -> signedAmountForWallet(txn, walletId))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal openingBalance = scale(closingBalance.subtract(netChange));

        BigDecimal runningBalance = openingBalance;
        List<StatementLineResponse> lines = new ArrayList<>();
        for (Transaction txn : transactions) {
            BigDecimal signedAmount = signedAmountForWallet(txn, walletId);
            runningBalance = scale(runningBalance.add(signedAmount));
            BigDecimal debit = signedAmount.signum() < 0 ? signedAmount.abs() : BigDecimal.ZERO;
            BigDecimal credit = signedAmount.signum() > 0 ? signedAmount : BigDecimal.ZERO;
            lines.add(new StatementLineResponse(
                    txn.getCreatedAt(),
                    txn.getReference(),
                    txn.getTransactionType().name(),
                    txn.getStatus().name(),
                    txn.getDescription(),
                    debit,
                    credit,
                    runningBalance));
        }

        return new AccountStatementResponse(
                formatAccountHolderName(wallet.getUser().getFirstName(), wallet.getUser().getLastName()),
                wallet.getWalletNumber(),
                wallet.getCurrency().name(),
                from,
                to,
                openingBalance,
                closingBalance,
                lines);
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] exportStatement(
            Long walletId, Long userId, LocalDateTime from, LocalDateTime to, StatementExportFormat format) {
        AccountStatementResponse statement = generateStatement(walletId, userId, from, to);
        return switch (format) {
            case CSV -> exportStatementCsv(statement).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            case PDF -> statementPdfExporter.export(statement);
        };
    }

    private String exportStatementCsv(AccountStatementResponse statement) {
        StringBuilder csv = new StringBuilder();
        csv.append("Account Holder,Wallet Number,Currency,Period Start,Period End,Opening Balance,Closing Balance\n");
        csv.append(escapeCsv(statement.accountHolderName())).append(',')
                .append(statement.walletNumber()).append(',')
                .append(statement.currency()).append(',')
                .append(CSV_DATE_FORMAT.format(statement.periodStart())).append(',')
                .append(CSV_DATE_FORMAT.format(statement.periodEnd())).append(',')
                .append(statement.openingBalance()).append(',')
                .append(statement.closingBalance()).append('\n');
        csv.append("Date,Reference,Type,Status,Description,Debit,Credit,Balance\n");
        for (StatementLineResponse line : statement.lines()) {
            csv.append(CSV_DATE_FORMAT.format(line.date())).append(',')
                    .append(escapeCsv(line.reference())).append(',')
                    .append(line.transactionType()).append(',')
                    .append(line.status()).append(',')
                    .append(escapeCsv(line.description())).append(',')
                    .append(line.debit()).append(',')
                    .append(line.credit()).append(',')
                    .append(line.balance()).append('\n');
        }
        return csv.toString();
    }

    private Wallet loadOwnedWallet(Long walletId, Long userId) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", walletId.toString()));
        if (!wallet.getUser().getId().equals(userId)) {
            throw new BusinessException("Wallet does not belong to user", HttpStatus.FORBIDDEN, ErrorCode.UNAUTHORIZED);
        }
        return wallet;
    }

    private static void validatePeriod(LocalDateTime from, LocalDateTime to) {
        if (from == null || to == null) {
            throw new BusinessException("Statement period start and end are required", HttpStatus.BAD_REQUEST);
        }
        if (from.isAfter(to)) {
            throw new BusinessException("Statement period start must be before end", HttpStatus.BAD_REQUEST);
        }
    }

    private static BigDecimal signedAmountForWallet(Transaction txn, Long walletId) {
        if (txn.getSourceWallet() != null && walletId.equals(txn.getSourceWallet().getId())) {
            return scale(txn.getAmount().negate());
        }
        if (txn.getDestWallet() != null && walletId.equals(txn.getDestWallet().getId())) {
            return scale(txn.getAmount());
        }
        return BigDecimal.ZERO;
    }

    private static String escapeCsv(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static String formatAccountHolderName(String firstName, String lastName) {
        String first = firstName != null ? firstName.trim() : "";
        String last = lastName != null ? lastName.trim() : "";
        return (first + " " + last).trim();
    }
}
