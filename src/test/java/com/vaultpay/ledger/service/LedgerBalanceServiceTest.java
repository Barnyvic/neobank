package com.vaultpay.ledger.service;

import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.impl.LedgerBalanceServiceImpl;
import com.vaultpay.wallet.entity.Wallet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("LedgerBalanceService Tests")
class LedgerBalanceServiceTest {

    @Mock
    private LedgerAccountRepository ledgerAccountRepository;

    @InjectMocks
    private LedgerBalanceServiceImpl ledgerBalanceService;

    @Test
    @DisplayName("should return balance from ledger account")
    void shouldReturnBalance() {
        Wallet wallet = Wallet.builder().id(1L).walletNumber("1111111111").build();
        LedgerAccount account = LedgerAccount.builder()
                .id(10L).wallet(wallet).balance(BigDecimal.valueOf(5000))
                .accountType(AccountType.ASSET).accountName("WALLET:1111111111")
                .build();
        when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.of(account));

        assertThat(ledgerBalanceService.getWalletBalance(1L)).isEqualByComparingTo(BigDecimal.valueOf(5000));
    }

    @Test
    @DisplayName("should throw when ledger account is missing")
    void shouldThrowWhenMissing() {
        when(ledgerAccountRepository.findByWalletId(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> ledgerBalanceService.getWalletBalance(1L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("should batch-load balances by wallet id")
    void shouldBatchLoadBalances() {
        Wallet wallet1 = Wallet.builder().id(1L).build();
        Wallet wallet2 = Wallet.builder().id(2L).build();
        when(ledgerAccountRepository.findByWalletIdIn(List.of(1L, 2L))).thenReturn(List.of(
                LedgerAccount.builder().wallet(wallet1).balance(BigDecimal.TEN)
                        .accountType(AccountType.ASSET).accountName("WALLET:1").build(),
                LedgerAccount.builder().wallet(wallet2).balance(BigDecimal.ONE)
                        .accountType(AccountType.ASSET).accountName("WALLET:2").build()));

        Map<Long, BigDecimal> balances = ledgerBalanceService.getWalletBalances(List.of(1L, 2L));

        assertThat(balances).containsEntry(1L, BigDecimal.TEN).containsEntry(2L, BigDecimal.ONE);
    }
}
