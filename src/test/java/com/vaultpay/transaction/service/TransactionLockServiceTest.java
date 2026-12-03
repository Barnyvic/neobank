package com.vaultpay.transaction.service;

import com.vaultpay.transaction.service.impl.TransactionLockServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("TransactionLockService (owner-checked lock)")
class TransactionLockServiceTest {

    private static final String KEY = "lock:txn:1:5";

    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> values;

    private TransactionLockServiceImpl locks;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(redis.opsForValue()).thenReturn(values);
        locks = new TransactionLockServiceImpl(redis);
    }

    @Test
    @DisplayName("acquire stores a unique token (not a constant) with a TTL")
    void acquireStoresUniqueToken() {
        when(values.setIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(true);

        assertThat(locks.acquireLock(1L, 5L)).isTrue();

        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(values).setIfAbsent(eq(KEY), token.capture(), ttl.capture());
        assertThat(token.getValue()).hasSizeGreaterThanOrEqualTo(32).isNotEqualTo("1");
        assertThat(ttl.getValue()).isGreaterThanOrEqualTo(Duration.ofSeconds(20));
        locks.releaseLock(1L, 5L);
    }

    @Test
    @DisplayName("release deletes only if the key still holds our token (compare-and-delete)")
    @SuppressWarnings("unchecked")
    void releaseIsCompareAndDelete() {
        when(values.setIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(true);
        locks.acquireLock(1L, 5L);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(values).setIfAbsent(eq(KEY), token.capture(), any(Duration.class));

        locks.releaseLock(1L, 5L);

        ArgumentCaptor<RedisScript<Long>> script = ArgumentCaptor.forClass(RedisScript.class);
        verify(redis).execute(script.capture(), eq(List.of(KEY)), eq(token.getValue()));
        assertThat(script.getValue().getScriptAsString()).contains("get").contains("del").contains("ARGV[1]");
        verify(redis, never()).delete(anyString());
    }

    @Test
    @DisplayName("a failed acquire records nothing, so releasing never deletes another request's lock")
    @SuppressWarnings("unchecked")
    void failedAcquireCannotReleaseSomeoneElsesLock() {
        when(values.setIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(false);

        assertThat(locks.acquireLock(1L, 5L)).isFalse();
        locks.releaseLock(1L, 5L);

        verify(redis, never()).execute(any(RedisScript.class), any(List.class), any(Object[].class));
        verify(redis, never()).delete(anyString());
    }

    @Test
    @DisplayName("releasing twice only talks to Redis once")
    @SuppressWarnings("unchecked")
    void doubleReleaseIsHarmless() {
        when(values.setIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(true);
        locks.acquireLock(1L, 5L);

        locks.releaseLock(1L, 5L);
        locks.releaseLock(1L, 5L);

        verify(redis, org.mockito.Mockito.times(1)).execute(any(RedisScript.class), any(List.class), any(Object[].class));
    }

    @Test
    @DisplayName("a thread cannot release a lock that another thread acquired")
    @SuppressWarnings("unchecked")
    void tokenIsNotSharedAcrossThreads() throws Exception {
        when(values.setIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(true);
        AtomicBoolean acquired = new AtomicBoolean();
        Thread other = new Thread(() -> acquired.set(locks.acquireLock(1L, 5L)));
        other.start();
        other.join();
        assertThat(acquired).isTrue();

        locks.releaseLock(1L, 5L); // this thread never held it

        verify(redis, never()).execute(any(RedisScript.class), any(List.class), any(Object[].class));
    }

    @Test
    @DisplayName("different wallets use different keys and tokens")
    @SuppressWarnings("unchecked")
    void independentWallets() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        assertThat(locks.acquireLock(1L, 5L)).isTrue();
        assertThat(locks.acquireLock(1L, 6L)).isTrue();
        locks.releaseLock(1L, 6L);

        verify(redis).execute(any(RedisScript.class), eq(List.of("lock:txn:1:6")), any(Object[].class));
        verify(redis, never()).execute(any(RedisScript.class), eq(List.of(KEY)), any(Object[].class));
        locks.releaseLock(1L, 5L);
    }
}
