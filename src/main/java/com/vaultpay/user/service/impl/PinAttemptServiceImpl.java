package com.vaultpay.user.service.impl;

import com.vaultpay.common.config.SecurityProperties;
import com.vaultpay.user.service.PinAttemptService;
import com.vaultpay.user.service.UserAccountLockService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class PinAttemptServiceImpl implements PinAttemptService {

    private static final String KEY_PREFIX = "auth:pin-attempts:";

    private final StringRedisTemplate redisTemplate;
    private final SecurityProperties securityProperties;
    private final UserAccountLockService userAccountLockService;

    @Override
    public void recordFailure(Long userId) {
        String key = KEY_PREFIX + userId;
        Long count = redisTemplate.opsForValue().increment(key);
        // Also repair a counter that lost its TTL (e.g. crash between INCR and EXPIRE), which would
        // otherwise lock the user out forever.
        Long ttl = redisTemplate.getExpire(key);
        if (count != null && (count == 1L || ttl == null || ttl < 0)) {
            redisTemplate.expire(key, securityProperties.getPin().getLockoutMinutes(), TimeUnit.MINUTES);
        }
        if (count != null && count >= securityProperties.getPin().getMaxAttempts()) {
            userAccountLockService.suspendForPinAbuse(userId);
        }
    }

    @Override
    public void recordSuccess(Long userId) {
        redisTemplate.delete(KEY_PREFIX + userId);
    }

    @Override
    public boolean isLocked(Long userId) {
        String value = redisTemplate.opsForValue().get(KEY_PREFIX + userId);
        if (value == null) {
            return false;
        }
        try {
            return Integer.parseInt(value) >= securityProperties.getPin().getMaxAttempts();
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
