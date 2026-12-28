package com.hearyou.alert;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.hearyou.persistence.entity.AlertDeadLetterEntity;
import com.hearyou.persistence.entity.CrisisTicketEntity;
import com.hearyou.persistence.entity.OnCallRosterEntity;
import com.hearyou.persistence.mapper.AlertDeadLetterMapper;
import com.hearyou.persistence.mapper.CrisisTicketMapper;
import com.hearyou.persistence.mapper.OnCallRosterMapper;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * On-Call L1 -> L2 -> L3 Crisis Alert Escalation State Machine.
 * Driven by Redis ZSet Delayed Queue + Redisson Distributed Lock + MySQL Roster & Dead-Letter Persistence.
 */
@Slf4j
@Service
public class EscalationStateMachineService {

    private static final String DELAY_QUEUE_KEY = "hearyou:alert:escalation:zset";
    private static final String TICKET_STATUS_PREFIX = "hearyou:ticket:status:";
    private static final String LOCK_PREFIX = "hearyou:lock:ticket:";

    private final StringRedisTemplate redisTemplate;
    private final RedissonClient redissonClient;
    private final OnCallRosterMapper rosterMapper;
    private final CrisisTicketMapper ticketMapper;
    private final AlertDeadLetterMapper deadLetterMapper;
    private final FeishuWebhookClient feishuWebhookClient;
    private final long timeoutSeconds;
    private final int maxLevel;

    public EscalationStateMachineService(
            StringRedisTemplate redisTemplate,
            RedissonClient redissonClient,
            OnCallRosterMapper rosterMapper,
            CrisisTicketMapper ticketMapper,
            AlertDeadLetterMapper deadLetterMapper,
            FeishuWebhookClient feishuWebhookClient,
            @Value("${hearyou.alert.escalation.timeout-seconds:300}") long timeoutSeconds,
            @Value("${hearyou.alert.escalation.max-level:3}") int maxLevel) {
        this.redisTemplate = redisTemplate;
        this.redissonClient = redissonClient;
        this.rosterMapper = rosterMapper;
        this.ticketMapper = ticketMapper;
        this.deadLetterMapper = deadLetterMapper;
        this.feishuWebhookClient = feishuWebhookClient;
        this.timeoutSeconds = timeoutSeconds;
        this.maxLevel = maxLevel;
    }

    public void scheduleEscalationCheck(String ticketNo, int currentLevel) {
        long executeAtEpochSec = Instant.now().getEpochSecond() + timeoutSeconds;
        String member = ticketNo + ":" + currentLevel;
        redisTemplate.opsForValue().setIfAbsent(TICKET_STATUS_PREFIX + ticketNo, "PENDING_ACK:" + currentLevel, 24, TimeUnit.HOURS);
        redisTemplate.opsForZSet().add(DELAY_QUEUE_KEY, member, executeAtEpochSec);
        log.info("[Escalation] Scheduled check for ticket={} level={} in {}s", ticketNo, currentLevel, timeoutSeconds);
    }

    public boolean acknowledgeTicket(String ticketNo, String counselorCode) {
        RLock lock = redissonClient.getLock(LOCK_PREFIX + ticketNo);
        try {
            if (!lock.tryLock(2, 10, TimeUnit.SECONDS)) {
                return false;
            }
            redisTemplate.opsForValue().set(TICKET_STATUS_PREFIX + ticketNo, "ACKED:" + counselorCode, 24, TimeUnit.HOURS);
            ticketMapper.update(null, new LambdaUpdateWrapper<CrisisTicketEntity>()
                    .eq(CrisisTicketEntity::getTicketNo, ticketNo)
                    .set(CrisisTicketEntity::getStatus, "ACKED")
                    .set(CrisisTicketEntity::getAckedBy, counselorCode)
                    .set(CrisisTicketEntity::getAckedAt, LocalDateTime.now()));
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
                continue;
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
                return;
            }

            int nextLevel = currentLevel + 1;
            if (nextLevel <= maxLevel) {
                redisTemplate.opsForValue().set(TICKET_STATUS_PREFIX + ticketNo, "PENDING_ACK:" + nextLevel, 24, TimeUnit.HOURS);
                OnCallRosterEntity target = rosterMapper.selectOne(new LambdaQueryWrapper<OnCallRosterEntity>()
                        .eq(OnCallRosterEntity::getEscalationLevel, nextLevel)
                        .eq(OnCallRosterEntity::getIsOnDuty, true)
                        .last("LIMIT 1"));

                ticketMapper.update(null, new LambdaUpdateWrapper<CrisisTicketEntity>()
                        .eq(CrisisTicketEntity::getTicketNo, ticketNo)
                        .set(CrisisTicketEntity::getEscalationLevel, nextLevel)
                        .set(target != null, CrisisTicketEntity::getAssignedCounselorId, target != null ? target.getId() : null));

                String webhook = target != null ? target.getWebhookOrAddr() : "YOUR_L" + nextLevel + "_WEBHOOK";
                feishuWebhookClient.sendInteractiveCrisisCard(
                        webhook, ticketNo, nextLevel, "HIGH",
                        "L" + currentLevel + " 超时未认领，已自动升级至 L" + nextLevel,
                        "/api/v1/tickets/" + ticketNo + "/ack");
                log.warn("[Escalation] Ticket={} unacknowledged at L{}, escalated to L{}", ticketNo, currentLevel, nextLevel);
                scheduleEscalationCheck(ticketNo, nextLevel);
            } else {
                redisTemplate.opsForValue().set(TICKET_STATUS_PREFIX + ticketNo, "ESCALATED_CRITICAL", 72, TimeUnit.HOURS);
                ticketMapper.update(null, new LambdaUpdateWrapper<CrisisTicketEntity>()
                        .eq(CrisisTicketEntity::getTicketNo, ticketNo)
                        .set(CrisisTicketEntity::getStatus, "ESCALATED_CRITICAL"));

                AlertDeadLetterEntity dl = new AlertDeadLetterEntity();
                dl.setTicketNo(ticketNo);
                dl.setEscalationLevel(maxLevel);
                dl.setTargetChannel("SUPERVISOR_ESCALATION");
                dl.setPayloadJson("{\"ticketNo\":\"" + ticketNo + "\",\"reason\":\"MAX_ESCALATION_UNACKNOWLEDGED\"}");
                dl.setErrorMessage("Reached max L" + maxLevel + " without counselor ACK");
                dl.setRetryCount(maxLevel);
                dl.setResolved(false);
                deadLetterMapper.insert(dl);
                log.error("[Escalation] Ticket={} reached max L{} without ACK! Persisted to alert_dead_letter.", ticketNo, maxLevel);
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
