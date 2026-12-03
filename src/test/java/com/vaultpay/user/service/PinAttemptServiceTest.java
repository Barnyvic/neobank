package com.vaultpay.user.service;

import com.vaultpay.common.config.SecurityProperties;
import com.vaultpay.user.service.impl.PinAttemptServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PinAttemptService")
class PinAttemptServiceTest {

    private static final String KEY = "auth:pin-attempts:7";

    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> values;
    @Mock private UserAccountLockService lockService;

    private PinAttemptServiceImpl service;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(values);
        service = new PinAttemptServiceImpl(redis, new SecurityProperties(), lockService);
    }

    @Test
    @DisplayName("the first failure starts the lockout window")
    void firstFailureSetsExpiry() {
        when(values.increment(KEY)).thenReturn(1L);
        when(redis.getExpire(KEY)).thenReturn(-1L);

        service.recordFailure(7L);

        verify(redis).expire(KEY, 30L, TimeUnit.MINUTES);
    }

    @Test
    @DisplayName("a counter that lost its TTL is repaired instead of locking the user out forever")
    void missingTtlIsRepaired() {
        when(values.increment(KEY)).thenReturn(3L);
        when(redis.getExpire(KEY)).thenReturn(-1L);

        service.recordFailure(7L);

        verify(redis).expire(KEY, 30L, TimeUnit.MINUTES);
    }

    @Test
    @DisplayName("an existing TTL is not extended on every failure")
    void existingTtlIsKept() {
        when(values.increment(KEY)).thenReturn(2L);
        when(redis.getExpire(KEY)).thenReturn(1200L);

        service.recordFailure(7L);

        verify(redis, never()).expire(eq(KEY), anyLong(), eq(TimeUnit.MINUTES));
    }

    @Test
    @DisplayName("the account is suspended when the maximum number of attempts is reached")
    void suspendsAtLimit() {
        when(values.increment(KEY)).thenReturn(5L);
        when(redis.getExpire(KEY)).thenReturn(100L);

        service.recordFailure(7L);

        verify(lockService).suspendForPinAbuse(7L);
    }

    @Test
    @DisplayName("below the limit the account is not suspended, and isLocked reflects the counter")
    void belowLimit() {
        when(values.increment(KEY)).thenReturn(4L);
        when(redis.getExpire(KEY)).thenReturn(100L);
        when(values.get(KEY)).thenReturn("4");

        service.recordFailure(7L);

        verify(lockService, never()).suspendForPinAbuse(anyLong());
        assertThat(service.isLocked(7L)).isFalse();
    }
}
