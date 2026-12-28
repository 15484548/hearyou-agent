package com.hearyou.redis;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.UUID;

/**
 * Atomic Redis + Lua Sliding Window Rate Limiter to protect LLM Token budget from abuse.
 */
@Slf4j
@Service
public class SlidingWindowRateLimiter {

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> rateLimitScript;

    public SlidingWindowRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.rateLimitScript = new DefaultRedisScript<>();
        this.rateLimitScript.setLocation(new ClassPathResource("lua/sliding_window_rate_limit.lua"));
        this.rateLimitScript.setResultType(Long.class);
    }

    public boolean tryAcquire(String dimensionKey, int maxRequests, long windowMillis) {
        try {
            String now = String.valueOf(System.currentTimeMillis());
            String window = String.valueOf(windowMillis);
            String limit = String.valueOf(maxRequests);
            String member = now + "-" + UUID.randomUUID().toString().substring(0, 8);

            Long allowed = redisTemplate.execute(
                    rateLimitScript,
                    Collections.singletonList(dimensionKey),
                    now, window, limit, member
            );
            return allowed != null && allowed == 1L;
        } catch (Exception e) {
            // Graceful degradation: do not block normal users if Redis has transient blip
            log.warn("[RateLimiter] Redis unavailable, failing open for key={}: {}", dimensionKey, e.getMessage());
            return true;
        }
    }
}
