package com.hearyou.alert;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Feishu Bot Interactive Crisis Alert Card Client.
 * Sends a structured high-priority card with an "Acknowledge (ACK)" callback button.
 */
@Slf4j
@Service
public class FeishuWebhookClient {

    private final WebClient webClient = WebClient.builder().build();

    public boolean sendInteractiveCrisisCard(String webhookUrl, String ticketNo, int escalationLevel,
                                             String riskLevel, String summary, String ackCallbackUrl) {
        if (webhookUrl == null || webhookUrl.isBlank() || webhookUrl.contains("YOUR_")) {
            log.info("[FeishuMock] Simulated L{} crisis card push for ticket={} risk={} ackUrl={}",
                    escalationLevel, ticketNo, riskLevel, ackCallbackUrl);
            return true;
        }

        Map<String, Object> cardPayload = Map.of(
                "msg_type", "interactive",
                "card", Map.of(
                        "header", Map.of(
                                "title", Map.of("tag", "plain_text",
                                        "content", "[HearYou 高危预警 L" + escalationLevel + "] 工单 " + ticketNo),
                                "template", "red"
                        ),
                        "elements", List.of(
                                Map.of("tag", "markdown",
                                        "content", "**风险等级**：" + riskLevel + "\n**脱敏摘要**：" + summary
                                                + "\n**超时未认领将自动升级至下一级值班人员**"),
                                Map.of("tag", "action", "actions", List.of(
                                        Map.of("tag", "button",
                                                "text", Map.of("tag", "plain_text", "content", "立即认领 (ACK)"),
                                                "type", "danger",
                                                "url", ackCallbackUrl)
                                ))
                        )
                )
        );

        try {
            webClient.post()
                    .uri(webhookUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(cardPayload)
                    .retrieve()
                    .toBodilessEntity()
                    .timeout(Duration.ofSeconds(3))
                    .block();
            return true;
        } catch (Exception e) {
            log.error("[Feishu] Webhook push failed for ticket={}: {}", ticketNo, e.getMessage());
            return false;
        }
    }
}
