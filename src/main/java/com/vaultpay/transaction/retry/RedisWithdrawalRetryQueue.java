package com.vaultpay.transaction.retry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class RedisWithdrawalRetryQueue implements WithdrawalRetryQueue {

    static final String QUEUE_KEY = "withdrawal:retry:queue";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Override
    public void schedule(WithdrawalRetryJob job, Instant executeAt) {
        try {
            String payload = objectMapper.writeValueAsString(job);
            redisTemplate.opsForZSet().add(QUEUE_KEY, payload, executeAt.toEpochMilli());
            log.debug("Scheduled withdrawal retry: ref={}, attempt={}, at={}",
                    job.reference(), job.attemptNumber(), executeAt);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize withdrawal retry job: " + job.reference(), e);
        }
    }

    @Override
    public List<WithdrawalRetryJob> pollDue(int batchSize) {
        long now = Instant.now().toEpochMilli();
        Set<String> members = redisTemplate.opsForZSet().rangeByScore(QUEUE_KEY, 0, now, 0, batchSize);
        if (members == null || members.isEmpty()) {
            return List.of();
        }

        List<WithdrawalRetryJob> jobs = new ArrayList<>(members.size());
        for (String member : members) {
            Long removed = redisTemplate.opsForZSet().remove(QUEUE_KEY, member);
            if (removed == null || removed == 0L) {
                continue;
            }
            try {
                jobs.add(objectMapper.readValue(member, WithdrawalRetryJob.class));
            } catch (JsonProcessingException e) {
                log.error("Dropping invalid withdrawal retry payload: {}", member, e);
            }
        }
        return jobs;
    }
}
