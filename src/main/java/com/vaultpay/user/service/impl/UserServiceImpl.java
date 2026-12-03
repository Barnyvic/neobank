package com.vaultpay.user.service.impl;

import com.vaultpay.auth.service.RefreshTokenStore;
import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.DuplicateResourceException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.common.exception.UnauthorizedException;
import com.vaultpay.ledger.service.LedgerBalanceService;
import com.vaultpay.auth.service.LoginAttemptService;
import com.vaultpay.user.dto.request.CloseAccountRequest;
import com.vaultpay.user.dto.request.SetTransactionPinRequest;
import com.vaultpay.user.dto.request.UpdateProfileRequest;
import com.vaultpay.user.dto.response.UserResponse;
import com.vaultpay.user.entity.User;
import com.vaultpay.user.enums.UserStatus;
import com.vaultpay.user.mapper.UserMapper;
import com.vaultpay.user.repository.UserRepository;
import com.vaultpay.user.service.PinAttemptService;
import com.vaultpay.user.service.UserService;
import com.vaultpay.wallet.entity.Wallet;
import com.vaultpay.wallet.enums.WalletStatus;
import com.vaultpay.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final WalletRepository walletRepository;
    private final PasswordEncoder passwordEncoder;
    private final PinAttemptService pinAttemptService;
    private final RefreshTokenStore refreshTokenStore;
    private final LedgerBalanceService ledgerBalanceService;
    private final AuditService auditService;
    private final LoginAttemptService loginAttemptService;

    @Override
    public UserResponse getUserById(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId));
        return UserMapper.toResponse(user);
    }

    @Override
    public UserResponse getUserByEmail(String email) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", email));
        return UserMapper.toResponse(user);
    }

    @Override
    public UserResponse updateProfile(Long userId, UpdateProfileRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId));

        if (request.firstName() != null && !request.firstName().isBlank()) {
            user.setFirstName(request.firstName().trim());
        }
        if (request.lastName() != null && !request.lastName().isBlank()) {
            user.setLastName(request.lastName().trim());
        }
        if (request.phoneNumber() != null && !request.phoneNumber().isBlank()) {
            String phone = request.phoneNumber().trim();
            userRepository.findByPhoneNumber(phone).ifPresent(existing -> {
                if (!existing.getId().equals(userId)) {
                    throw new DuplicateResourceException("User", phone);
                }
            });
            user.setPhoneNumber(phone);
        }

        user = userRepository.save(user);
        auditService.record(
                AuditEntityType.USER,
                userId,
                AuditAction.PROFILE_UPDATED,
                userId,
                Map.of("phoneNumber", user.getPhoneNumber()));
        return UserMapper.toResponse(user);
    }

    @Override
    public void setTransactionPin(Long userId, SetTransactionPinRequest request) {
        if (!request.pin().equals(request.confirmPin())) {
            throw new BusinessException("PIN and confirmation do not match");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId));

        // Changing the PIN is as sensitive as the PIN itself: a stolen access token alone must not be
        // enough to replace it and then move money.
        requireCurrentPassword(user, request.currentPassword());
        user.setTransactionPin(passwordEncoder.encode(request.pin()));
        userRepository.save(user);
        auditService.record(
                AuditEntityType.USER, userId, AuditAction.TRANSACTION_PIN_SET, userId, Map.of());
    }

    @Override
    public boolean verifyTransactionPin(Long userId, String pin) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId.toString()));

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new BusinessException(
                    "Account is suspended. Please contact support.",
                    HttpStatus.FORBIDDEN,
                    ErrorCode.ACCOUNT_LOCKED);
        }

        if (pinAttemptService.isLocked(userId)) {
            throw new BusinessException(
                    "Account is suspended due to too many failed transaction PIN attempts. Please contact support.",
                    HttpStatus.FORBIDDEN,
                    ErrorCode.ACCOUNT_LOCKED);
        }

        if (user.getTransactionPin() == null || user.getTransactionPin().isBlank()) {
            return false;
        }

        boolean matches = passwordEncoder.matches(pin, user.getTransactionPin());
        if (matches) {
            pinAttemptService.recordSuccess(userId);
        } else {
            pinAttemptService.recordFailure(userId);
        }
        return matches;
    }

    /**
     * Checks the account password for a sensitive action, sharing the login lockout so these
     * endpoints cannot be used to guess the password around the login rate limit.
     */
    private void requireCurrentPassword(User user, String password) {
        String email = user.getEmail();
        if (loginAttemptService.isLocked(email)) {
            throw new BusinessException(
                    "Too many failed password attempts. Please try again later.",
                    HttpStatus.TOO_MANY_REQUESTS,
                    ErrorCode.ACCOUNT_LOCKED);
        }
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            loginAttemptService.recordFailure(email);
            throw new UnauthorizedException("Invalid password");
        }
        loginAttemptService.recordSuccess(email);
    }

    @Override
    @Transactional
    public void closeAccount(Long userId, CloseAccountRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId));

        if (user.getStatus() == UserStatus.CLOSED) {
            throw new BusinessException("Account is already closed", HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST);
        }

        requireCurrentPassword(user, request.password());

        List<Wallet> wallets = walletRepository.findByUserId(userId);
        for (Wallet wallet : wallets) {
            BigDecimal balance = ledgerBalanceService.getWalletBalance(wallet.getId());
            if (balance.compareTo(BigDecimal.ZERO) != 0) {
                throw new BusinessException(
                        "All wallet balances must be zero before closing your account",
                        HttpStatus.BAD_REQUEST,
                        ErrorCode.BAD_REQUEST);
            }
            if (walletRepository.hasInFlightOutbound(wallet.getId())) {
                throw new BusinessException(
                        "You have a withdrawal in progress. Wait for it to finish before closing your account",
                        HttpStatus.CONFLICT,
                        ErrorCode.TRANSACTION_IN_PROGRESS);
            }
        }

        user.setStatus(UserStatus.CLOSED);
        userRepository.save(user);

        for (Wallet wallet : wallets) {
            wallet.setStatus(WalletStatus.CLOSED);
        }
        walletRepository.saveAll(wallets);
        refreshTokenStore.revokeAllForUser(userId);

        auditService.record(
                AuditEntityType.USER,
                userId,
                AuditAction.ACCOUNT_CLOSED,
                userId,
                Map.of("walletCount", wallets.size()));
    }
}
