package com.vaultpay.transaction.retry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultpay.common.config.AppConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("RedisWithdrawalRetryQueue Tests")
class RedisWithdrawalRetryQueueTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ZSetOperations<String, String> zSetOperations;

    private RedisWithdrawalRetryQueue queue;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        queue = new RedisWithdrawalRetryQueue(redisTemplate, new AppConfig().objectMapper());
    }

    @Test
    @DisplayName("should add serialized job to Redis sorted set")
    void shouldScheduleJob() {
        WithdrawalRetryJob job = new WithdrawalRetryJob(
                1L, "WTH-1", "058", "0123456789", BigDecimal.TEN, "NGN", 1);
        Instant executeAt = Instant.parse("2026-06-01T12:00:00Z");

        queue.schedule(job, executeAt);

        verify(zSetOperations).add(
                eq(RedisWithdrawalRetryQueue.QUEUE_KEY),
                argThat(payload -> payload.contains("WTH-1")),
                eq((double) executeAt.toEpochMilli()));
    }

    @Test
    @DisplayName("should atomically remove and deserialize due jobs")
    void shouldPollDueJobs() {
        String payload = """
                {"transactionId":1,"reference":"WTH-1","bankCode":"058","accountNumber":"0123456789",\
                "amount":10,"currency":"NGN","attemptNumber":2}""";
        Set<String> members = new LinkedHashSet<>(List.of(payload));
        when(zSetOperations.rangeByScore(eq(RedisWithdrawalRetryQueue.QUEUE_KEY), eq(0.0), anyDouble(), eq(0L), eq(10L)))
                .thenReturn(members);
        when(zSetOperations.remove(RedisWithdrawalRetryQueue.QUEUE_KEY, payload)).thenReturn(1L);

        List<WithdrawalRetryJob> jobs = queue.pollDue(10);

        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).reference()).isEqualTo("WTH-1");
        assertThat(jobs.get(0).attemptNumber()).isEqualTo(2);
    }
}
