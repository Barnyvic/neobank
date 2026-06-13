package com.vaultpay.auth.service.impl;

import com.vaultpay.auth.service.LoginRateLimitService;
import com.vaultpay.common.exception.BusinessException;
import com.vaultpay.common.exception.ErrorCode;
import com.vaultpay.common.ratelimit.RateLimitProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Service
@RequiredArgsConstructor
public class LoginRateLimitServiceImpl implements LoginRateLimitService {

    private final LettuceBasedProxyManager proxyManager;
    private final RateLimitProperties rateLimitProperties;

    @Override
    public void checkAllowed(String email) {
        if (!rateLimitProperties.isEnabled()) {
            return;
        }

        byte[] key = ("login:email:" + email.toLowerCase()).getBytes(StandardCharsets.UTF_8);
        BucketConfiguration configuration = BucketConfiguration.builder()
                .addLimit(Bandwidth.simple(
                        rateLimitProperties.getLogin().getRequestsPerMinute(),
                        Duration.ofMinutes(1)))
                .build();
        Bucket bucket = proxyManager.builder().build(key, configuration);

        if (!bucket.tryConsume(1)) {
            throw new BusinessException(
                    "Too many login attempts. Please try again later.",
                    HttpStatus.TOO_MANY_REQUESTS,
                    ErrorCode.RATE_LIMITED);
        }
    }
}
