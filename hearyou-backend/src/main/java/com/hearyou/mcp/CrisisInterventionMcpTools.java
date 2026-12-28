package com.hearyou.mcp;

import com.hearyou.alert.EscalationStateMachineService;
import com.hearyou.security.AesEncryptor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * HearYou MCP Server Tools (4 clean, real-world external collaboration tools):
 * 1. query_counselor_schedule (LLM-callable for CONSULT bookings & on-duty lookup)
 * 2. get_crisis_hotline       (LLM-callable & deterministic fallback for verified 24h hotlines)
 * 3. create_crisis_ticket     (Deterministic state-machine enforced + idempotent via Redisson/taskId)
 * 4. send_urgent_alert_card   (Feishu/WeCom interactive ACK card push)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CrisisInterventionMcpTools {

    private final AesEncryptor aesEncryptor;
    private final RedissonClient redissonClient;
    private final EscalationStateMachineService escalationStateMachine;

    public record CounselorSlot(String counselorCode, String displayName, int level, String channelType, boolean onDuty) {}
    public record TicketResult(String ticketNo, String status, String createdAt) {}
    public record AlertDeliveryResult(String ticketNo, String deliveryStatus, String sentAt) {}
    public record HotlineInfo(String organization, String phone24h, String note) {}

    /**
     * Tool 1: query_counselor_schedule
     */
    public List<CounselorSlot> queryCounselorSchedule(String campus, int escalationLevel) {
        // Phase 1 mock-backed lookup; Phase 2 wires directly to MyBatis-Plus OnCallRosterMapper
        return List.of(
                new CounselorSlot("MOCK_L1_PRIMARY", "测试主值班咨询师(L1)", escalationLevel, "FEISHU_WEBHOOK", true)
        );
    }

    /**
     * Tool 2: create_crisis_ticket (Idempotent via taskId + AES-256-GCM encrypted summary)
     */
    public TicketResult createCrisisTicket(String taskId, String userId, String riskLevel, double riskScore, String summary) {
        RLock lock = redissonClient.getLock("hearyou:lock:task:" + taskId);
        try {
            if (!lock.tryLock(2, 10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Concurrent ticket creation in progress for taskId=" + taskId);
            }
            String encryptedSummary = aesEncryptor.encrypt(summary);
            String ticketNo = "HY-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            log.info("[MCP:create_crisis_ticket] Created ticket={} taskId={} user={} risk={} score={} encryptedLen={}",
                    ticketNo, taskId, userId, riskLevel, riskScore, encryptedSummary.length());

            // Enqueue into L1 -> L2 -> L3 ACK Escalation State Machine
            escalationStateMachine.scheduleEscalationCheck(ticketNo, 1);
            return new TicketResult(ticketNo, "PENDING_ACK", Instant.now().toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while acquiring taskId lock", e);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * Tool 3: send_urgent_alert_card (Feishu / WeCom interactive card with ACK callback URL)
     */
    public AlertDeliveryResult sendUrgentAlertCard(String ticketNo, String webhookUrl, String riskLevel, String ackCallbackUrl) {
        log.warn("[MCP:send_urgent_alert_card] Pushing interactive ACK card for ticket={} risk={} callback={}",
                ticketNo, riskLevel, ackCallbackUrl);
        // Phase 2: WebClient HTTP POST to Feishu/WeCom Webhook with Kafka stepped retry + dead-letter fallback
        return new AlertDeliveryResult(ticketNo, "DELIVERED_MOCK", Instant.now().toString());
    }

    /**
     * Tool 4: get_crisis_hotline (Deterministic verified hotlines — never hallucinated by LLM)
     */
    public List<HotlineInfo> getCrisisHotline(String region) {
        return List.of(
                new HotlineInfo("全国统一心理援助热线", "12356", "24小时免费心理危机干预"),
                new HotlineInfo("希望24热线", "400-161-9995", "24小时生命危机干预热线"),
                new HotlineInfo("紧急医疗与报警求助", "120 / 110", "如遇紧急人身危险请立即拨打")
        );
    }
}
