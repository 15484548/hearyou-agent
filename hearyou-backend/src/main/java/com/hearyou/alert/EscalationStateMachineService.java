package com.hearyou.alert;

import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * On-Call L1 -> L2 -> L3 Crisis Alert Escalation State Machine.
 * Driven by Redis ZSet Delayed Queue + Redisson Distributed Lock for idempotent ticket escalation.
 *
 * State transitions: PENDING_ACK (L1) --[timeout]--> PENDING_ACK (L2) --[timeout]--> ESCALATED_CRITICAL (L3)
 * Any level --[counselor clicks ACK]--> ACKED (terminates escalation).
 */
@Slf4j
@Service
public class EscalationStateMachineService {

    private static final String DELAY_QUEUE_KEY = "hearyou:alert:escalation:zset";
    private static final String TICKET_STATUS_PREFIX = "hearyou:ticket:status:";
    private static final String LOCK_PREFIX = "hearyou:lock:ticket:";

    private final StringRedisTemplate redisTemplate;
    private final RedissonClient redissonClient;
    private final long timeoutSeconds;
    private final int maxLevel;

    public EscalationStateMachineService(
            StringRedisTemplate redisTemplate,
            RedissonClient redissonClient,
            @Value("${hearyou.alert.escalation.timeout-seconds:300}") long timeoutSeconds,
            @Value("${hearyou.alert.escalation.max-level:3}") int maxLevel) {
        this.redisTemplate = redisTemplate;
        this.redissonClient = redissonClient;
        this.timeoutSeconds = timeoutSeconds;
        this.maxLevel = maxLevel;
    }

    /**
     * Enqueues a newly created L1 crisis ticket into the delayed escalation queue.
     */
    public void scheduleEscalationCheck(String ticketNo, int currentLevel) {
        long executeAtEpochSec = Instant.now().getEpochSecond() + timeoutSeconds;
        String member = ticketNo + ":" + currentLevel;
        redisTemplate.opsForValue().setIfAbsent(TICKET_STATUS_PREFIX + ticketNo, "PENDING_ACK:" + currentLevel, 24, TimeUnit.HOURS);
        redisTemplate.opsForZSet().add(DELAY_QUEUE_KEY, member, executeAtEpochSec);
        log.info("[Escalation] Scheduled check for ticket={} level={} in {}s", ticketNo, currentLevel, timeoutSeconds);
    }

    /**
     * Invoked when an on-call counselor clicks the "Acknowledge (ACK)" button on Feishu/WeCom card.
     */
    public boolean acknowledgeTicket(String ticketNo, String counselorCode) {
        RLock lock = redissonClient.getLock(LOCK_PREFIX + ticketNo);
        try {
            if (!lock.tryLock(2, 10, TimeUnit.SECONDS)) {
                return false;
            }
            redisTemplate.opsForValue().set(TICKET_STATUS_PREFIX + ticketNo, "ACKED:" + counselorCode, 24, TimeUnit.HOURS);
            log.info("[Escalation] Ticket={} ACKED by counselor={}. Escalation terminated.", ticketNo, counselorCode);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Polls Redis ZSet delayed queue every 5 seconds for unacknowledged tickets that exceeded SLA.
     */
    @Scheduled(fixedDelay = 5000)
    public void pollDueEscalations() {
        long now = Instant.now().getEpochSecond();
        Set<String> dueItems = redisTemplate.opsForZSet().rangeByScore(DELAY_QUEUE_KEY, 0, now, 0, 50);
        if (dueItems == null || dueItems.isEmpty()) {
            return;
        }
        for (String member : dueItems) {
            Long removed = redisTemplate.opsForZSet().remove(DELAY_QUEUE_KEY, member);
            if (removed == null || removed == 0) {
                continue; // Already claimed by another instance
            }
            processEscalationItem(member);
        }
    }

    private void processEscalationItem(String member) {
        String[] parts = member.split(":");
        if (parts.length != 2) {
            return;
        }
        String ticketNo = parts[0];
        int currentLevel = Integer.parseInt(parts[1]);

        RLock lock = redissonClient.getLock(LOCK_PREFIX + ticketNo);
        try {
            if (!lock.tryLock(1, 10, TimeUnit.SECONDS)) {
                return;
            }
            String status = redisTemplate.opsForValue().get(TICKET_STATUS_PREFIX + ticketNo);
            if (status != null && status.startsWith("ACKED:")) {
                log.debug("[Escalation] Ticket={} already ACKED, skipping.", ticketNo);
                return;
            }

            int nextLevel = currentLevel + 1;
            if (nextLevel <= maxLevel) {
                redisTemplate.opsForValue().set(TICKET_STATUS_PREFIX + ticketNo, "PENDING_ACK:" + nextLevel, 24, TimeUnit.HOURS);
                log.warn("[Escalation] Ticket={} unacknowledged at L{}, escalating to L{}!", ticketNo, currentLevel, nextLevel);
                // TODO: Dispatch MCP send_urgent_alert_card to nextLevel on_call_roster target
                scheduleEscalationCheck(ticketNo, nextLevel);
            } else {
                redisTemplate.opsForValue().set(TICKET_STATUS_PREFIX + ticketNo, "ESCALATED_CRITICAL", 72, TimeUnit.HOURS);
                log.error("[Escalation] Ticket={} reached max L{} without ACK! Persisting to alert_dead_letter.", ticketNo, maxLevel);
                // TODO: Persist into MySQL alert_dead_letter for manual supervisor follow-up
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}
