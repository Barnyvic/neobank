package com.vaultpay.ledger.service.impl;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.entity.LedgerEntry;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.ledger.enums.EntryType;
import com.vaultpay.ledger.repository.JournalEntryRepository;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.vaultpay.common.util.MoneyUtil.scale;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class LedgerServiceImpl implements LedgerService {

    private final JournalEntryRepository journalEntryRepository;
    private final LedgerAccountRepository ledgerAccountRepository;

    @Override
    @Transactional
    public JournalEntry postJournalEntry(JournalEntry journalEntry) {
        validateBalanced(journalEntry);

        JournalEntry saved = journalEntryRepository.save(journalEntry);

        // Lock accounts in ascending id order so concurrent postings that touch the same pair of
        // accounts in opposite directions (A->B and B->A) cannot deadlock.
        List<LedgerEntry> lockOrder = new ArrayList<>(saved.getEntries());
        lockOrder.sort(Comparator.comparing(entry -> entry.getLedgerAccount().getId()));

        for (LedgerEntry entry : lockOrder) {
            LedgerAccount account = ledgerAccountRepository.findByIdWithLock(entry.getLedgerAccount().getId())
                    .orElseThrow(() -> new BusinessException(
                            "Ledger account not found: " + entry.getLedgerAccount().getId(),
                            HttpStatus.INTERNAL_SERVER_ERROR));

            BigDecimal adjustment = computeAdjustment(account.getAccountType(), entry.getEntryType(), entry.getAmount());
            account.setBalance(scale(account.getBalance().add(adjustment)));
            ledgerAccountRepository.save(account);
        }

        log.debug("Posted journal entry ref={}, entries={}", saved.getReference(), saved.getEntries().size());
        return saved;
    }

    @Override
    @Transactional
    public JournalEntry createTransferEntry(
            LedgerAccount sourceAccount, LedgerAccount destAccount,
            BigDecimal amount, String reference, String description) {

        JournalEntry journal = JournalEntry.builder()
                .reference(reference)
                .description(description)
                .build();

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(sourceAccount)
                .entryType(EntryType.DEBIT)
                .amount(amount)
                .build());

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(destAccount)
                .entryType(EntryType.CREDIT)
                .amount(amount)
                .build());

        return postJournalEntry(journal);
    }

    @Override
    @Transactional
    public JournalEntry createFundingReceiveEntry(
            LedgerAccount paystackLiabilityAccount, LedgerAccount fundingSuspenseAccount,
            BigDecimal amount, String reference, String description) {

        JournalEntry journal = JournalEntry.builder()
                .reference(reference)
                .description(description)
                .build();

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(paystackLiabilityAccount)
                .entryType(EntryType.DEBIT)
                .amount(amount)
                .build());

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(fundingSuspenseAccount)
                .entryType(EntryType.CREDIT)
                .amount(amount)
                .build());

        return postJournalEntry(journal);
    }

    @Override
    @Transactional
    public JournalEntry createFundingReleaseEntry(
            LedgerAccount fundingSuspenseAccount, LedgerAccount userAccount,
            BigDecimal amount, String reference, String description) {

        JournalEntry journal = JournalEntry.builder()
                .reference(reference)
                .description(description)
                .build();

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(fundingSuspenseAccount)
                .entryType(EntryType.DEBIT)
                .amount(amount)
                .build());

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(userAccount)
                .entryType(EntryType.CREDIT)
                .amount(amount)
                .build());

        return postJournalEntry(journal);
    }

    @Override
    @Transactional
    public JournalEntry createWithdrawalHoldEntry(
            LedgerAccount userAccount, LedgerAccount withdrawalSuspenseAccount,
            BigDecimal amount, String reference, String description) {

        JournalEntry journal = JournalEntry.builder()
                .reference(reference)
                .description(description)
                .build();

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(userAccount)
                .entryType(EntryType.DEBIT)
                .amount(amount)
                .build());

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(withdrawalSuspenseAccount)
                .entryType(EntryType.CREDIT)
                .amount(amount)
                .build());

        return postJournalEntry(journal);
    }

    @Override
    @Transactional
    public JournalEntry createWithdrawalSettlementEntry(
            LedgerAccount withdrawalSuspenseAccount, LedgerAccount paystackLiabilityAccount,
            BigDecimal amount, String reference, String description) {

        JournalEntry journal = JournalEntry.builder()
                .reference(reference)
                .description(description)
                .build();

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(withdrawalSuspenseAccount)
                .entryType(EntryType.DEBIT)
                .amount(amount)
                .build());

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(paystackLiabilityAccount)
                .entryType(EntryType.CREDIT)
                .amount(amount)
                .build());

        return postJournalEntry(journal);
    }

    @Override
    @Transactional
    public JournalEntry createWithdrawalReleaseEntry(
            LedgerAccount withdrawalSuspenseAccount, LedgerAccount userAccount,
            BigDecimal amount, String reference, String description) {

        JournalEntry journal = JournalEntry.builder()
                .reference(reference)
                .description(description)
                .build();

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(withdrawalSuspenseAccount)
                .entryType(EntryType.DEBIT)
                .amount(amount)
                .build());

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(userAccount)
                .entryType(EntryType.CREDIT)
                .amount(amount)
                .build());

        return postJournalEntry(journal);
    }

    @Override
    @Transactional
    public JournalEntry createWithdrawalUnsettleEntry(
            LedgerAccount withdrawalSuspenseAccount, LedgerAccount paystackLiabilityAccount,
            BigDecimal amount, String reference, String description) {

        JournalEntry journal = JournalEntry.builder()
                .reference(reference)
                .description(description)
                .build();

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(paystackLiabilityAccount)
                .entryType(EntryType.DEBIT)
                .amount(amount)
                .build());

        journal.addEntry(LedgerEntry.builder()
                .ledgerAccount(withdrawalSuspenseAccount)
                .entryType(EntryType.CREDIT)
                .amount(amount)
                .build());

        return postJournalEntry(journal);
    }

    @Override
    @Transactional
    public LedgerAccount getOrCreateSystemAccount(String accountName) {
        Optional<LedgerAccount> existing = ledgerAccountRepository
                .findByAccountNameAndAccountType(accountName, AccountType.LIABILITY);
        if (existing.isPresent()) {
            return existing.get();
        }

        try {
            LedgerAccount account = LedgerAccount.builder()
                    .accountName(accountName)
                    .accountType(AccountType.LIABILITY)
                    .build();
            return ledgerAccountRepository.save(account);
        } catch (DataIntegrityViolationException ex) {
            return ledgerAccountRepository
                    .findByAccountNameAndAccountType(accountName, AccountType.LIABILITY)
                    .orElseThrow(() -> new BusinessException(
                            "Failed to resolve system ledger account: " + accountName,
                            HttpStatus.INTERNAL_SERVER_ERROR));
        }
    }

    private void validateBalanced(JournalEntry journalEntry) {
        BigDecimal totalDebits = BigDecimal.ZERO;
        BigDecimal totalCredits = BigDecimal.ZERO;

        for (LedgerEntry entry : journalEntry.getEntries()) {
            if (entry.getAmount() == null || entry.getAmount().signum() <= 0) {
                throw new BusinessException("Journal entry amounts must be positive", HttpStatus.INTERNAL_SERVER_ERROR);
            }
            if (entry.getEntryType() == EntryType.DEBIT) {
                totalDebits = totalDebits.add(entry.getAmount());
            } else {
                totalCredits = totalCredits.add(entry.getAmount());
            }
        }

        if (totalDebits.compareTo(totalCredits) != 0) {
            throw new BusinessException(
                    "Unbalanced journal entry: debits=" + totalDebits + " credits=" + totalCredits,
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private BigDecimal computeAdjustment(AccountType accountType, EntryType entryType, BigDecimal amount) {
        boolean naturalDebit = accountType == AccountType.ASSET || accountType == AccountType.EXPENSE;
        if (naturalDebit) {
            return entryType == EntryType.DEBIT ? amount : amount.negate();
        } else {
            return entryType == EntryType.CREDIT ? amount : amount.negate();
        }
    }
}
