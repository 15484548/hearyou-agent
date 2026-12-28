package com.hearyou.redis;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Redis Short-Term Dialogue Memory:
 * Maintains a 10-turn (20 messages: USER + ASSISTANT) sliding window per sessionId + userId.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShortTermMemoryService {

    private static final String KEY_PREFIX = "hearyou:memory:";
    private static final int MAX_MESSAGES = 20; // 10 turns
    private static final long TTL_HOURS = 24;

    private final StringRedisTemplate redisTemplate;

    public void appendMessage(String userId, String sessionId, String role, String content) {
        String key = buildKey(userId, sessionId);
        try {
            redisTemplate.opsForList().rightPush(key, role + ": " + content);
            redisTemplate.opsForList().trim(key, -MAX_MESSAGES, -1);
            redisTemplate.expire(key, TTL_HOURS, TimeUnit.HOURS);
        } catch (Exception e) {
            log.warn("[Memory] Failed to append message to Redis key={}: {}", key, e.getMessage());
        }
    }

    public List<String> getRecent10Turns(String userId, String sessionId) {
        String key = buildKey(userId, sessionId);
        try {
            List<String> items = redisTemplate.opsForList().range(key, 0, -1);
            return items != null ? items : Collections.emptyList();
        } catch (Exception e) {
            log.warn("[Memory] Failed to read Redis memory key={}: {}", key, e.getMessage());
            return Collections.emptyList();
        }
    }

    private String buildKey(String userId, String sessionId) {
        return KEY_PREFIX + userId + ":" + sessionId;
    }
}
