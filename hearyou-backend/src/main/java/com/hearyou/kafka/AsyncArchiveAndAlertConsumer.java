package com.hearyou.kafka;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hearyou.alert.FeishuWebhookClient;
import com.hearyou.persistence.entity.AlertDeadLetterEntity;
import com.hearyou.persistence.entity.ChatRecordEntity;
import com.hearyou.persistence.mapper.AlertDeadLetterMapper;
import com.hearyou.persistence.mapper.ChatRecordMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Kafka Async Consumers:
 * 1. hearyou.chat.archive -> Persists AES-256-GCM encrypted dialogue records into MySQL chat_record.
 * 2. hearyou.alert.retry  -> Retries failed webhook cards and persists exhausted events to alert_dead_letter.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AsyncArchiveAndAlertConsumer {

    private final ChatRecordMapper chatRecordMapper;
    private final AlertDeadLetterMapper deadLetterMapper;
    private final FeishuWebhookClient feishuWebhookClient;
    private final AsyncArchiveAndAlertProducer producer;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @KafkaListener(topics = AsyncArchiveAndAlertProducer.TOPIC_CHAT_ARCHIVE, groupId = "hearyou-archive-group")
    public void consumeChatArchive(String payloadJson) {
        try {
            Map<String, Object> msg = objectMapper.readValue(payloadJson, new TypeReference<>() {});
            ChatRecordEntity entity = new ChatRecordEntity();
            entity.setSessionId(String.valueOf(msg.get("sessionId")));
            entity.setUserId(Long.parseLong(String.valueOf(msg.get("userId"))));
            entity.setRole(String.valueOf(msg.get("role")));
            entity.setContent(String.valueOf(msg.get("content"))); // Auto-encrypted by AesStringTypeHandler
            entity.setIntent(String.valueOf(msg.get("intent")));
            entity.setEmotionLabel(String.valueOf(msg.getOrDefault("emotion", "NORMAL")));
            entity.setFusionScore(new BigDecimal(String.valueOf(msg.getOrDefault("score", "0.0"))));
            if (msg.get("ttftMs") != null) {
                entity.setTtftMs(((Number) msg.get("ttftMs")).intValue());
            }
            chatRecordMapper.insert(entity);
        } catch (Exception e) {
            log.warn("[Kafka:Archive] Failed to persist archived chat record: {}", e.getMessage());
        }
    }

    @KafkaListener(topics = AsyncArchiveAndAlertProducer.TOPIC_ALERT_RETRY, groupId = "hearyou-alert-retry-group")
    public void consumeAlertRetry(String payloadJson) {
        try {
            Map<String, Object> msg = objectMapper.readValue(payloadJson, new TypeReference<>() {});
            String ticketNo = String.valueOf(msg.get("ticketNo"));
            String webhookUrl = String.valueOf(msg.get("webhookUrl"));
            int level = ((Number) msg.getOrDefault("level", 1)).intValue();
            String riskLevel = String.valueOf(msg.getOrDefault("riskLevel", "HIGH"));
            String summary = String.valueOf(msg.getOrDefault("summary", "High-risk alert"));
            String ackUrl = String.valueOf(msg.getOrDefault("ackCallbackUrl", ""));
            int attempt = ((Number) msg.getOrDefault("attempt", 1)).intValue();

            boolean ok = feishuWebhookClient.sendInteractiveCrisisCard(webhookUrl, ticketNo, level, riskLevel, summary, ackUrl);
            if (!ok) {
                if (attempt >= AsyncArchiveAndAlertProducer.STEPPED_RETRY_DELAYS_SEC.length) {
                    AlertDeadLetterEntity dl = new AlertDeadLetterEntity();
                    dl.setTicketNo(ticketNo);
                    dl.setEscalationLevel(level);
                    dl.setTargetChannel("FEISHU_WEBHOOK");
                    dl.setPayloadJson(payloadJson);
                    dl.setErrorMessage("Exhausted stepped retries");
                    dl.setRetryCount(attempt);
                    dl.setResolved(false);
                    deadLetterMapper.insert(dl);
                    log.error("[Kafka:AlertRetry] Ticket={} persisted to alert_dead_letter after {} attempts", ticketNo, attempt);
                } else {
                    producer.publishAlertRetry(ticketNo, payloadJson, attempt);
                }
            }
        } catch (Exception e) {
            log.warn("[Kafka:AlertRetry] Failed to process retry event: {}", e.getMessage());
        }
    }
}
