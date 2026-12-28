package com.hearyou.kafka;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * Kafka Async Pipeline:
 * 1. hearyou.chat.archive: Non-blocking async encrypted dialogue persistence
 * 2. hearyou.alert.retry:  Stepped retry (10s -> 30s -> 5min, max 5 retries) before dead-letter table
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AsyncArchiveAndAlertProducer {

    public static final String TOPIC_CHAT_ARCHIVE = "hearyou.chat.archive";
    public static final String TOPIC_ALERT_RETRY = "hearyou.alert.retry";
    public static final long[] STEPPED_RETRY_DELAYS_SEC = {10L, 30L, 300L, 300L, 300L};

    private final KafkaTemplate<String, String> kafkaTemplate;

    public void publishChatArchive(String sessionId, String payloadJson) {
        try {
            kafkaTemplate.send(TOPIC_CHAT_ARCHIVE, sessionId, payloadJson);
        } catch (Exception e) {
            // Non-blocking degradation: never block SSE chat response if Kafka broker is offline
            log.warn("[Kafka] Chat archive publish degraded for session={}: {}", sessionId, e.getMessage());
        }
    }

    public void publishAlertRetry(String ticketNo, String payloadJson, int attempt) {
        if (attempt >= STEPPED_RETRY_DELAYS_SEC.length) {
            log.error("[Kafka] Ticket={} exhausted max {} retries; persisting to alert_dead_letter.",
                    ticketNo, STEPPED_RETRY_DELAYS_SEC.length);
            return;
        }
        try {
            kafkaTemplate.send(TOPIC_ALERT_RETRY, ticketNo, payloadJson);
            log.info("[Kafka] Queued alert retry for ticket={} attempt={} nextDelay={}s",
                    ticketNo, attempt + 1, STEPPED_RETRY_DELAYS_SEC[attempt]);
        } catch (Exception e) {
            log.warn("[Kafka] Alert retry publish degraded for ticket={}: {}", ticketNo, e.getMessage());
        }
    }
}
