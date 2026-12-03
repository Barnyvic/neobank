package com.vaultpay.auth.service;

import com.vaultpay.auth.service.impl.RedisRefreshTokenStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("RedisRefreshTokenStore")
class RedisRefreshTokenStoreTest {

    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> values;
    @Mock private SetOperations<String, String> sets;

    private RedisRefreshTokenStore store;

    @BeforeEach
    void setUp() {
        store = new RedisRefreshTokenStore(redis);
        ReflectionTestUtils.setField(store, "refreshTokenTtlHours", 168L);
        org.mockito.Mockito.lenient().when(redis.opsForValue()).thenReturn(values);
        org.mockito.Mockito.lenient().when(redis.opsForSet()).thenReturn(sets);
    }

    @Test
    @DisplayName("a new token is stored and indexed under its user, both with a TTL")
    void createTokenIndexesUser() {
        String token = store.createToken(7L);

        verify(values).set(eq("auth:refresh:" + token), eq("7"), eq(Duration.ofHours(168)));
        verify(sets).add("auth:refresh:user:7", token);
        verify(redis).expire("auth:refresh:user:7", Duration.ofHours(168));
    }

    @Test
    @DisplayName("tokens are long, URL-safe and unique")
    void tokensAreRandom() {
        String a = store.createToken(1L);
        String b = store.createToken(1L);

        assertThat(a).isNotEqualTo(b).hasSizeGreaterThanOrEqualTo(40).matches("[A-Za-z0-9_-]+");
    }

    @Test
    @DisplayName("consume atomically reads and deletes, and returns the user id")
    void consumeIsAtomic() {
        when(values.getAndDelete("auth:refresh:tok")).thenReturn("42");

        assertThat(store.consume("tok")).isEqualTo(42L);

        verify(values).getAndDelete("auth:refresh:tok");
        verify(sets).remove("auth:refresh:user:42", "tok");
        // never the racy get-then-delete pair
        verify(values, never()).get(anyString());
        verify(redis, never()).delete(anyString());
    }

    @Test
    @DisplayName("a token that was already redeemed yields null (second concurrent caller loses)")
    void consumeSecondTimeIsNull() {
        when(values.getAndDelete("auth:refresh:tok")).thenReturn("42").thenReturn(null);

        assertThat(store.consume("tok")).isEqualTo(42L);
        assertThat(store.consume("tok")).isNull();
    }

    @Test
    @DisplayName("blank or null tokens are rejected without touching Redis")
    void consumeBlank() {
        assertThat(store.consume(null)).isNull();
        assertThat(store.consume("  ")).isNull();
        store.revoke(null);
        verifyNoInteractions(values, sets);
    }

    @Test
    @DisplayName("a corrupt stored value is treated as an invalid token")
    void consumeCorruptValue() {
        when(values.getAndDelete("auth:refresh:tok")).thenReturn("not-a-number");

        assertThat(store.consume("tok")).isNull();
    }

    @Test
    @DisplayName("revokeAllForUser deletes exactly that user's tokens via the index, with no KEYS scan")
    void revokeAllUsesIndex() {
        when(sets.members("auth:refresh:user:9")).thenReturn(Set.of("t1", "t2"));

        store.revokeAllForUser(9L);

        verify(redis).delete("auth:refresh:t1");
        verify(redis).delete("auth:refresh:t2");
        verify(redis).delete("auth:refresh:user:9");
        verify(redis, never()).keys(any());
    }

    @Test
    @DisplayName("revokeAllForUser with no tokens is a no-op")
    void revokeAllEmpty() {
        when(sets.members("auth:refresh:user:9")).thenReturn(null);

        store.revokeAllForUser(9L);

        verify(redis).delete("auth:refresh:user:9");
    }

    @Test
    @DisplayName("revoke deletes the token and removes it from the user's index")
    void revokeCleansIndex() {
        when(values.getAndDelete("auth:refresh:tok")).thenReturn("5");

        store.revoke("tok");

        verify(sets).remove("auth:refresh:user:5", "tok");
    }
}
