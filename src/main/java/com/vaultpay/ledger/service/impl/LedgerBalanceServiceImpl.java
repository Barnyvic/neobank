package com.vaultpay.ledger.service.impl;

import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerBalanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LedgerBalanceServiceImpl implements LedgerBalanceService {

    private final LedgerAccountRepository ledgerAccountRepository;

    @Override
    @Transactional(readOnly = true)
    public BigDecimal getWalletBalance(Long walletId) {
        return ledgerAccountRepository.findByWalletId(walletId)
                .map(LedgerAccount::getBalance)
                .orElseThrow(() -> new ResourceNotFoundException("LedgerAccount", walletId.toString()));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, BigDecimal> getWalletBalances(Collection<Long> walletIds) {
        if (walletIds == null || walletIds.isEmpty()) {
            return Map.of();
        }
        return ledgerAccountRepository.findByWalletIdIn(walletIds).stream()
                .collect(Collectors.toMap(account -> account.getWallet().getId(), LedgerAccount::getBalance));
    }
}
