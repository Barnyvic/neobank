package com.vaultpay.ledger.service;

import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;

import java.math.BigDecimal;

public interface LedgerService {

    JournalEntry postJournalEntry(JournalEntry journalEntry);

    JournalEntry createTransferEntry(
            LedgerAccount sourceAccount,
            LedgerAccount destAccount,
            BigDecimal amount,
            String reference,
            String description
    );

    JournalEntry createFundingReceiveEntry(
            LedgerAccount paystackLiabilityAccount,
            LedgerAccount fundingSuspenseAccount,
            BigDecimal amount,
            String reference,
            String description
    );

    JournalEntry createFundingReleaseEntry(
            LedgerAccount fundingSuspenseAccount,
            LedgerAccount userAccount,
            BigDecimal amount,
            String reference,
            String description
    );

    JournalEntry createWithdrawalHoldEntry(
            LedgerAccount userAccount,
            LedgerAccount withdrawalSuspenseAccount,
            BigDecimal amount,
            String reference,
            String description
    );

    JournalEntry createWithdrawalSettlementEntry(
            LedgerAccount withdrawalSuspenseAccount,
            LedgerAccount paystackLiabilityAccount,
            BigDecimal amount,
            String reference,
            String description
    );

    JournalEntry createWithdrawalReleaseEntry(
            LedgerAccount withdrawalSuspenseAccount,
            LedgerAccount userAccount,
            BigDecimal amount,
            String reference,
            String description
    );

    LedgerAccount getOrCreateSystemAccount(String accountName);
}
