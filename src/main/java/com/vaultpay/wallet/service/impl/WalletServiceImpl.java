package com.vaultpay.wallet.service.impl;

import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.DuplicateResourceException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.ledger.entity.LedgerAccount;
import com.vaultpay.ledger.enums.AccountType;
import com.vaultpay.ledger.repository.LedgerAccountRepository;
import com.vaultpay.ledger.service.LedgerBalanceService;
import com.vaultpay.user.entity.User;
import com.vaultpay.user.repository.UserRepository;
import com.vaultpay.wallet.dto.request.CreateWalletRequest;
import com.vaultpay.wallet.dto.response.BalanceResponse;
import com.vaultpay.wallet.dto.response.WalletResponse;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.Currency;
import com.vaultpay.wallet.enums.WalletStatus;
import com.vaultpay.wallet.repository.WalletRepository;
import com.vaultpay.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.vaultpay.common.config.CacheConfig.*;
import static com.vaultpay.common.util.ReferenceGenerator.generateWalletNumber;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class WalletServiceImpl implements WalletService {

    private static final int MAX_GENERATION_ATTEMPTS = 10;

    private final WalletRepository walletRepository;
    private final UserRepository userRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerBalanceService ledgerBalanceService;
    private final AuditService auditService;

    @Override
    @Transactional
    @CacheEvict(value = WALLETS_BY_USER, key = "#userId")
    public WalletResponse createWallet(Long userId, CreateWalletRequest request) {
        Currency currency;
        try {
            currency = Currency.valueOf(request.currency().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessException("Unsupported currency: " + request.currency(), HttpStatus.BAD_REQUEST);
        }

        if (walletRepository.existsByUserIdAndCurrency(userId, currency)) {
            throw new DuplicateResourceException("Wallet", currency.name());
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId.toString()));

        String walletNumber = generateUniqueWalletNumber();

        Wallet wallet = Wallet.builder()
                .user(user)
                .walletNumber(walletNumber)
                .currency(currency)
                .build();
        wallet = walletRepository.save(wallet);

        LedgerAccount ledgerAccount = LedgerAccount.builder()
                .accountName("WALLET:" + walletNumber)
                // A customer's balance is money the bank owes them: a credit-normal LIABILITY account.
                // (ASSET would invert every sign: credits would shrink the balance.)
                .accountType(AccountType.LIABILITY)
                .wallet(wallet)
                .build();
        ledgerAccountRepository.save(ledgerAccount);

        log.debug("Created wallet {} for user {}", walletNumber, userId);
        auditService.record(
                AuditEntityType.WALLET,
                wallet.getId(),
                AuditAction.WALLET_CREATED,
                userId,
                Map.of("walletNumber", walletNumber, "currency", currency.name()));
        return WalletResponse.from(wallet, BigDecimal.ZERO);
    }

    @Override
    @Transactional(readOnly = true)
    @Cacheable(value = WALLET_BY_ID, key = "T(com.vaultpay.common.config.CacheConfig).walletUserCacheKey(#userId, #walletId)")
    public WalletResponse getWalletById(Long walletId, Long userId) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", walletId.toString()));
        assertOwnership(wallet, userId);
        BigDecimal balance = ledgerBalanceService.getWalletBalance(walletId);
        return WalletResponse.from(wallet, balance);
    }

    @Override
    @Transactional(readOnly = true)
    @Cacheable(value = WALLETS_BY_USER, key = "#userId")
    public List<WalletResponse> getWalletsByUserId(Long userId) {
        List<Wallet> wallets = walletRepository.findByUserId(userId);
        Map<Long, BigDecimal> balances = ledgerBalanceService.getWalletBalances(
                wallets.stream().map(Wallet::getId).toList());
        return wallets.stream()
                .map(wallet -> WalletResponse.from(wallet, balances.get(wallet.getId())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    @Cacheable(value = WALLET_BALANCE, key = "T(com.vaultpay.common.config.CacheConfig).walletUserCacheKey(#userId, #walletId)")
    public BalanceResponse getBalance(Long walletId, Long userId) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", walletId.toString()));
        assertOwnership(wallet, userId);
        LedgerAccount ledgerAccount = ledgerAccountRepository.findByWalletId(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("LedgerAccount", walletId.toString()));
        return BalanceResponse.from(wallet, ledgerAccount);
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = WALLET_BY_ID, key = "T(com.vaultpay.common.config.CacheConfig).walletUserCacheKey(#userId, #walletId)"),
            @CacheEvict(value = WALLET_BALANCE, key = "T(com.vaultpay.common.config.CacheConfig).walletUserCacheKey(#userId, #walletId)")
    })
    public void freezeWallet(Long walletId, Long userId) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", walletId.toString()));
        assertOwnership(wallet, userId);

        if (wallet.getStatus() == WalletStatus.FROZEN) {
            throw new BusinessException("Wallet is already frozen", HttpStatus.CONFLICT, ErrorCode.CONFLICT);
        }

        wallet.setStatus(WalletStatus.FROZEN);
        walletRepository.save(wallet);
        auditService.record(
                AuditEntityType.WALLET, walletId, AuditAction.WALLET_FROZEN, userId, Map.of());
        log.debug("Froze wallet {}", walletId);
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(value = WALLET_BY_ID, key = "T(com.vaultpay.common.config.CacheConfig).walletUserCacheKey(#userId, #walletId)"),
            @CacheEvict(value = WALLET_BALANCE, key = "T(com.vaultpay.common.config.CacheConfig).walletUserCacheKey(#userId, #walletId)")
    })
    public void unfreezeWallet(Long walletId, Long userId) {
        Wallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet", walletId.toString()));
        assertOwnership(wallet, userId);

        if (wallet.getStatus() != WalletStatus.FROZEN) {
            throw new BusinessException("Wallet is not frozen", HttpStatus.CONFLICT, ErrorCode.CONFLICT);
        }

        wallet.setStatus(WalletStatus.ACTIVE);
        walletRepository.save(wallet);
        auditService.record(
                AuditEntityType.WALLET, walletId, AuditAction.WALLET_UNFROZEN, userId, Map.of());
        log.debug("Unfroze wallet {}", walletId);
    }

    private void assertOwnership(Wallet wallet, Long userId) {
        if (!wallet.getUser().getId().equals(userId)) {
            throw new BusinessException("Wallet does not belong to user", HttpStatus.FORBIDDEN, ErrorCode.UNAUTHORIZED);
        }
    }

    private String generateUniqueWalletNumber() {
        for (int attempt = 0; attempt < MAX_GENERATION_ATTEMPTS; attempt++) {
            String number = generateWalletNumber();
            if (walletRepository.findByWalletNumber(number).isEmpty()) {
                return number;
            }
        }
        throw new BusinessException("Unable to generate unique wallet number", HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
