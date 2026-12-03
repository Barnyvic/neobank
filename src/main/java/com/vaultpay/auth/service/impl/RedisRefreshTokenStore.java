package com.vaultpay.auth.service.impl;

import com.vaultpay.auth.service.RefreshTokenStore;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class RedisRefreshTokenStore implements RefreshTokenStore {

    private static final String KEY_PREFIX = "auth:refresh:";
    private static final String USER_INDEX_PREFIX = "auth:refresh:user:";

    private final StringRedisTemplate redisTemplate;
    private final SecureRandom secureRandom = new SecureRandom();

    @Value("${auth.refresh-token.ttl-hours:168}") 
    private long refreshTokenTtlHours;

    @Override
    public String createToken(Long userId) {
        String token = generateToken();
        String key = KEY_PREFIX + token;
        Duration ttl = Duration.ofHours(refreshTokenTtlHours);
        redisTemplate.opsForValue().set(key, userId.toString(), ttl);
        // Per-user index so "log out everywhere" does not need to scan the whole keyspace.
        String indexKey = USER_INDEX_PREFIX + userId;
        redisTemplate.opsForSet().add(indexKey, token);
        redisTemplate.expire(indexKey, ttl);
        return token;
    }

    @Override
    public Long getUserId(String refreshToken) {
        String key = KEY_PREFIX + refreshToken;
        String value = redisTemplate.opsForValue().get(key);
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public Long consume(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return null;
        }
        String value = redisTemplate.opsForValue().getAndDelete(KEY_PREFIX + refreshToken);
        if (value == null) {
            return null;
        }
        try {
            Long userId = Long.parseLong(value);
            redisTemplate.opsForSet().remove(USER_INDEX_PREFIX + userId, refreshToken);
            return userId;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public void revoke(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        String key = KEY_PREFIX + refreshToken;
        String value = redisTemplate.opsForValue().getAndDelete(key);
        if (value != null) {
            redisTemplate.opsForSet().remove(USER_INDEX_PREFIX + value, refreshToken);
        }
    }

    @Override
    public void revokeAllForUser(Long userId) {
        String indexKey = USER_INDEX_PREFIX + userId;
        Set<String> tokens = redisTemplate.opsForSet().members(indexKey);
        if (tokens != null) {
            tokens.forEach(token -> redisTemplate.delete(KEY_PREFIX + token));
        }
        redisTemplate.delete(indexKey);
    }

    private String generateToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}

