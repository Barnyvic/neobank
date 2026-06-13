package com.vaultpay.ledger.service;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;

public interface LedgerBalanceService {

    BigDecimal getWalletBalance(Long walletId);

    Map<Long, BigDecimal> getWalletBalances(Collection<Long> walletIds);
}
