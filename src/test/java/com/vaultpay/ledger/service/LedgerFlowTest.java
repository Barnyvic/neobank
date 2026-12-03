package com.vaultpay.ledger.service;

import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.ledger.entity.JournalEntry;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.entity.LedgerEntry;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.ledger.enums.EntryType;
import com.vaultpay.ledger.repository.JournalEntryRepository;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.impl.LedgerServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * End-to-end ledger behaviour using the real {@link LedgerServiceImpl} against in-memory accounts,
 * built exactly as production builds them (customer wallets are credit-normal LIABILITY accounts).
 * These pin down the sign convention: deposits must increase a customer's balance, outgoing
 * transfers and withdrawals must decrease it.
 */
@DisplayName("Ledger money-flow tests")
class LedgerFlowTest {

    private LedgerAccountRepository accounts;
    private LedgerServiceImpl ledger;
    private final Map<Long, LedgerAccount> store = new HashMap<>();

    private LedgerAccount alice;
    private LedgerAccount bob;
    private LedgerAccount paystack;
    private LedgerAccount fundingSuspense;
    private LedgerAccount withdrawalSuspense;

    @BeforeEach
    void setUp() {
        accounts = mock(LedgerAccountRepository.class);
        JournalEntryRepository journals = mock(JournalEntryRepository.class);
        when(journals.save(any(JournalEntry.class))).thenAnswer(inv -> inv.getArgument(0));
        when(accounts.findByIdWithLock(anyLong())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.<Long>getArgument(0))));
        when(accounts.save(any(LedgerAccount.class))).thenAnswer(inv -> inv.getArgument(0));
        ledger = new LedgerServiceImpl(journals, accounts);

        alice = account(1L, "WALLET:alice", AccountType.LIABILITY);
        bob = account(2L, "WALLET:bob", AccountType.LIABILITY);
        paystack = account(10L, "PAYSTACK_LIABILITY", AccountType.LIABILITY);
        fundingSuspense = account(11L, "FUNDING_SUSPENSE", AccountType.LIABILITY);
        withdrawalSuspense = account(12L, "WITHDRAWAL_SUSPENSE", AccountType.LIABILITY);
    }

    private LedgerAccount account(Long id, String name, AccountType type) {
        LedgerAccount account = LedgerAccount.builder()
                .id(id).accountName(name).accountType(type).balance(BigDecimal.ZERO).build();
        store.put(id, account);
        return account;
    }

    private void fund(LedgerAccount user, String amount, String ref) {
        BigDecimal value = new BigDecimal(amount);
        ledger.createFundingReceiveEntry(paystack, fundingSuspense, value, ref + "-RCV", "received");
        ledger.createFundingReleaseEntry(fundingSuspense, user, value, ref + "-REL", "released");
    }

    private static void assertBalance(LedgerAccount account, String expected) {
        assertThat(account.getBalance()).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("a deposit increases the customer's balance (it must not go negative)")
    void depositIncreasesBalance() {
        fund(alice, "1000.00", "FND-1");

        assertBalance(alice, "1000.00");
        assertBalance(fundingSuspense, "0.00");
    }

    @Test
    @DisplayName("a transfer moves money from sender to recipient")
    void transferMovesMoney() {
        fund(alice, "1000.00", "FND-1");

        ledger.createTransferEntry(alice, bob, new BigDecimal("400.00"), "TRF-1", "transfer");

        assertBalance(alice, "600.00");
        assertBalance(bob, "400.00");
    }

    @Test
    @DisplayName("total customer money is conserved across funding and transfers")
    void moneyIsConserved() {
        fund(alice, "1000.00", "FND-1");
        fund(bob, "250.00", "FND-2");
        ledger.createTransferEntry(alice, bob, new BigDecimal("123.45"), "TRF-1", "transfer");
        ledger.createTransferEntry(bob, alice, new BigDecimal("23.45"), "TRF-2", "transfer");

        assertBalance(alice, "900.00");
        assertBalance(bob, "350.00");
        // customer balances equal what Paystack holds for us (Paystack is debited on receipt)
        assertThat(alice.getBalance().add(bob.getBalance()).add(paystack.getBalance())).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a withdrawal hold reduces the balance and settlement leaves it reduced")
    void withdrawalHoldAndSettlement() {
        fund(alice, "1000.00", "FND-1");

        ledger.createWithdrawalHoldEntry(alice, withdrawalSuspense, new BigDecimal("300.00"), "WTH-1", "hold");
        assertBalance(alice, "700.00");
        assertBalance(withdrawalSuspense, "300.00");

        ledger.createWithdrawalSettlementEntry(withdrawalSuspense, paystack, new BigDecimal("300.00"), "WTH-1-STL", "settled");
        assertBalance(alice, "700.00");
        assertBalance(withdrawalSuspense, "0.00");
        // Paystack held 1000, 300 left the building: net -700 (debit-side liability)
        assertBalance(paystack, "-700.00");
    }

    @Test
    @DisplayName("a failed withdrawal is refunded in full")
    void failedWithdrawalIsRefunded() {
        fund(alice, "1000.00", "FND-1");
        ledger.createWithdrawalHoldEntry(alice, withdrawalSuspense, new BigDecimal("300.00"), "WTH-1", "hold");

        ledger.createWithdrawalReleaseEntry(withdrawalSuspense, alice, new BigDecimal("300.00"), "REV-1", "refund");

        assertBalance(alice, "1000.00");
        assertBalance(withdrawalSuspense, "0.00");
    }

    @Test
    @DisplayName("a payout reversed after settlement restores both the customer and the Paystack account")
    void reversalAfterSettlement() {
        fund(alice, "1000.00", "FND-1");
        ledger.createWithdrawalHoldEntry(alice, withdrawalSuspense, new BigDecimal("300.00"), "WTH-1", "hold");
        ledger.createWithdrawalSettlementEntry(withdrawalSuspense, paystack, new BigDecimal("300.00"), "WTH-1-STL", "settled");

        ledger.createWithdrawalUnsettleEntry(withdrawalSuspense, paystack, new BigDecimal("300.00"), "WTH-1-UNSTL", "unsettle");
        ledger.createWithdrawalReleaseEntry(withdrawalSuspense, alice, new BigDecimal("300.00"), "REV-1", "refund");

        assertBalance(alice, "1000.00");
        assertBalance(withdrawalSuspense, "0.00");
        assertBalance(paystack, "-1000.00");
    }

    @Test
    @DisplayName("accounts are locked in ascending id order whatever the posting direction")
    void locksInAscendingIdOrder() {
        ledger.createTransferEntry(bob, alice, new BigDecimal("1.00"), "TRF-BA", "b to a");

        InOrder order = inOrder(accounts);
        order.verify(accounts).findByIdWithLock(1L);
        order.verify(accounts).findByIdWithLock(2L);
    }

    @Test
    @DisplayName("opposite-direction postings lock in the same order (no deadlock pattern)")
    void oppositeDirectionsLockSameOrder() {
        ledger.createTransferEntry(alice, bob, new BigDecimal("1.00"), "TRF-AB", "a to b");
        ledger.createTransferEntry(bob, alice, new BigDecimal("1.00"), "TRF-BA", "b to a");

        InOrder order = inOrder(accounts);
        order.verify(accounts).findByIdWithLock(1L);
        order.verify(accounts).findByIdWithLock(2L);
        order.verify(accounts).findByIdWithLock(1L);
        order.verify(accounts).findByIdWithLock(2L);
    }

    @Test
    @DisplayName("zero, negative and unbalanced single-line journals are rejected")
    void rejectsInvalidJournals() {
        assertThatThrownBy(() -> ledger.createTransferEntry(alice, bob, BigDecimal.ZERO, "Z", "zero"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("positive");
        assertThatThrownBy(() -> ledger.createTransferEntry(alice, bob, new BigDecimal("-5"), "N", "negative"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("positive");

        JournalEntry single = JournalEntry.builder().reference("ONE").description("one line").build();
        single.addEntry(LedgerEntry.builder().ledgerAccount(alice).entryType(EntryType.DEBIT)
                .amount(BigDecimal.TEN).build());
        assertThatThrownBy(() -> ledger.postJournalEntry(single))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Unbalanced");
        assertBalance(alice, "0.00");
    }
}
