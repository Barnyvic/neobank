package com.vaultpay.transaction.service;

import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.user.entity.User;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.Currency;
import com.vaultpay.wallet.enums.WalletStatus;

import java.math.BigDecimal;

final class TransactionTestFixtures {

    private TransactionTestFixtures() {
    }

    static Wallet buildWallet(Long id, String number, WalletStatus status, User user, BigDecimal balance) {
        return Wallet.builder()
                .id(id).walletNumber(number).currency(Currency.NGN)
                .status(status).user(user).balance(balance)
                .build();
    }

    static LedgerAccount buildLedgerAccount(Long id, Wallet wallet) {
        return LedgerAccount.builder()
                .id(id).accountName("WALLET:" + wallet.getWalletNumber())
                .accountType(AccountType.ASSET).wallet(wallet)
                .balance(wallet.getBalance())
                .build();
    }
}
