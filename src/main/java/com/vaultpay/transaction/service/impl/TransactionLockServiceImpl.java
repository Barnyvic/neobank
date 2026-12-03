package com.vaultpay.transaction.service.impl;

import com.vaultpay.transaction.service.TransactionLockService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Per-wallet transaction lock held in Redis.
 *
 * <p>Each acquisition stores a unique token and release only deletes the key if it still holds that
 * token (compare-and-delete in one Lua call). Without that, a slow request whose lock had already
 * expired would delete the lock now owned by a newer request and let two operations overlap.
 *
 * <p>The token is remembered per thread: acquire and release always run on the same request thread
 * (see the try/finally in the transfer and withdrawal services), so the public API stays unchanged.
 */
@Service
@RequiredArgsConstructor
public class TransactionLockServiceImpl implements TransactionLockService {

    // Long enough to cover the gateway call a withdrawal makes while holding the lock
    // (connect 5s + read 15s), so the lock does not expire under a healthy request.
    private static final Duration LOCK_TTL = Duration.ofSeconds(30);
    private static final String KEY_PREFIX = "lock:txn:";

    private static final RedisScript<Long> RELEASE_IF_OWNER = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private static final ThreadLocal<Map<String, String>> HELD = ThreadLocal.withInitial(HashMap::new);

    private final StringRedisTemplate redisTemplate;

    private static String key(Long userId, Long walletId) {
        return KEY_PREFIX + userId + ":" + walletId;
    }

    @Override
    public boolean acquireLock(Long userId, Long walletId) {
        String key = key(userId, walletId);
        String token = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(key, token, LOCK_TTL);
        if (Boolean.TRUE.equals(acquired)) {
            HELD.get().put(key, token);
            return true;
        }
        return false;
    }

    @Override
    public void releaseLock(Long userId, Long walletId) {
        String key = key(userId, walletId);
        Map<String, String> held = HELD.get();
        String token = held.remove(key);
        if (held.isEmpty()) {
            HELD.remove();
        }
        if (token == null) {
            // This thread never held the lock (or already released it): never delete someone else's.
            return;
        }
        redisTemplate.execute(RELEASE_IF_OWNER, List.of(key), token);
    }
}
