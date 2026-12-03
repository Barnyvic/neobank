package com.vaultpay.auth.service.impl;

import com.vaultpay.auth.dto.request.LoginRequest;
import com.vaultpay.auth.dto.request.RegisterRequest;
import com.vaultpay.auth.dto.response.AuthResponse;
import com.vaultpay.auth.mapper.AuthMapper;
import com.vaultpay.auth.security.UserPrincipal;
import com.vaultpay.auth.service.AccessTokenStore;
import com.vaultpay.auth.service.AuthService;
import com.vaultpay.auth.service.JwtService;
import com.vaultpay.auth.service.LoginAttemptService;
import com.vaultpay.auth.service.LoginRateLimitService;
import com.vaultpay.auth.service.RefreshTokenStore;
import com.vaultpay.auth.service.TokenBlacklistService;
import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditRequestContext;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.DuplicateResourceException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.exception.UnauthorizedException;
import com.vaultpay.user.entity.User;
import com.vaultpay.user.enums.KycLevel;
import com.vaultpay.user.enums.UserStatus;
import com.vaultpay.user.repository.UserRepository;
import com.vaultpay.wallet.dto.request.CreateWalletRequest;
import com.vaultpay.wallet.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final RefreshTokenStore refreshTokenStore;
    private final LoginAttemptService loginAttemptService;
    private final LoginRateLimitService loginRateLimitService;
    private final TokenBlacklistService tokenBlacklistService;
    private final AccessTokenStore accessTokenStore;
    private final WalletService walletService;
    private final AuditService auditService;
    private final AuditRequestContext auditRequestContext;

    @Value("${app.jwt.access-token-expiration-ms:900000}")
    private long accessTokenExpirationMs;

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String email = request.email().trim().toLowerCase();
        String phone = request.phoneNumber().trim();

        if (userRepository.existsByEmail(email)) {
            throw new DuplicateResourceException("User", email);
        }
        if (userRepository.existsByPhoneNumber(phone)) {
            throw new DuplicateResourceException("User", phone);
        }

        User user = User.builder()
                .email(email)
                .phoneNumber(phone)
                .firstName(request.firstName().trim())
                .lastName(request.lastName().trim())
                .passwordHash(passwordEncoder.encode(request.password()))
                .status(UserStatus.ACTIVE)
                .kycLevel(KycLevel.TIER_1)
                .transactionPin(null)
                .build();
        user = userRepository.save(user);

        walletService.createWallet(user.getId(), new CreateWalletRequest("NGN"));

        auditService.record(
                AuditEntityType.USER,
                user.getId(),
                AuditAction.REGISTER,
                user.getId(),
                Map.of("email", email));

        String accessToken = jwtService.generateAccessToken(user.getId());
        String refreshToken = refreshTokenStore.createToken(user.getId());
        long expiresIn = accessTokenExpirationMs / 1000;

        return AuthMapper.toResponse(accessToken, refreshToken, expiresIn);
    }

    @Override
    public AuthResponse login(LoginRequest request) {
        String email = request.email().trim().toLowerCase();

        loginRateLimitService.checkAllowed(email);

        if (loginAttemptService.isLocked(email)) {
            throw new BusinessException(
                    "Account temporarily locked due to too many failed login attempts. Please try again later.",
                    HttpStatus.TOO_MANY_REQUESTS,
                    ErrorCode.ACCOUNT_LOCKED);
        }

        try {
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(email, request.password()));

            loginAttemptService.recordSuccess(email);

            UserPrincipal principal = (UserPrincipal) authentication.getPrincipal();
            Long userId = principal.getUser().getId();

            String accessToken = jwtService.generateAccessToken(userId);
            String refreshToken = refreshTokenStore.createToken(userId);
            long expiresIn = accessTokenExpirationMs / 1000;

            auditService.record(
                    AuditEntityType.AUTH,
                    userId,
                    AuditAction.LOGIN_SUCCESS,
                    userId,
                    Map.of("email", email));

            return AuthMapper.toResponse(accessToken, refreshToken, expiresIn);
        } catch (BadCredentialsException e) {
            loginAttemptService.recordFailure(email);
            auditService.record(
                    AuditEntityType.AUTH,
                    0L,
                    AuditAction.LOGIN_FAILED,
                    null,
                    Map.of("email", email));
            throw e;
        }
    }

    @Override
    public AuthResponse refreshToken(String refreshToken) {
        // Atomic redeem: two concurrent refreshes with the same token cannot both succeed.
        Long userId = refreshTokenStore.consume(refreshToken);
        if (userId == null) {
            throw new UnauthorizedException("Invalid or expired refresh token");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UnauthorizedException("User not found"));

        // A suspended or closed account must not be able to keep minting tokens.
        if (user.getStatus() != UserStatus.ACTIVE) {
            refreshTokenStore.revokeAllForUser(userId);
            throw new UnauthorizedException("Account is not active");
        }

        String newRefreshToken = refreshTokenStore.createToken(user.getId());

        String accessToken = jwtService.generateAccessToken(user.getId());
        long expiresIn = accessTokenExpirationMs / 1000;

        return AuthMapper.toResponse(accessToken, newRefreshToken, expiresIn);
    }

    @Override
    public void logout(String accessToken, String refreshToken) {
        if (accessToken != null) {
            String jti = jwtService.extractJti(accessToken);
            if (jti != null) {
                long remaining = jwtService.getRemainingValiditySeconds(accessToken);
                tokenBlacklistService.blacklist(jti, remaining);
                accessTokenStore.revoke(jti);
            }
        }
        refreshTokenStore.revoke(refreshToken);

        auditRequestContext.currentUserId().ifPresent(userId -> auditService.record(
                AuditEntityType.AUTH, userId, AuditAction.LOGOUT, userId, Map.of()));
    }
}
