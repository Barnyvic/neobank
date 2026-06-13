package com.vaultpay.user.service.impl;

import com.vaultpay.auth.service.RefreshTokenStore;
import com.vaultpay.common.audit.AuditAction;
import com.vaultpay.common.audit.AuditEntityType;
import com.vaultpay.common.audit.AuditService;
import com.vaultpay.common.exception.ResourceNotFoundException;
import com.vaultpay.user.entity.User;
import com.vaultpay.user.enums.UserStatus;
import com.vaultpay.user.repository.UserRepository;
import com.vaultpay.user.service.UserAccountLockService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserAccountLockServiceImpl implements UserAccountLockService {

    private final UserRepository userRepository;
    private final RefreshTokenStore refreshTokenStore;
    private final AuditService auditService;

    @Override
    @Transactional
    public void suspendForPinAbuse(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId.toString()));

        if (user.getStatus() != UserStatus.ACTIVE) {
            return;
        }

        user.setStatus(UserStatus.SUSPENDED);
        userRepository.save(user);
        refreshTokenStore.revokeAllForUser(userId);

        auditService.record(
                AuditEntityType.USER,
                userId,
                AuditAction.ACCOUNT_SUSPENDED_PIN_ABUSE,
                userId,
                Map.of("reason", "Exceeded maximum transaction PIN attempts"));

        log.warn("Account suspended after transaction PIN abuse: userId={}", userId);
    }
}
