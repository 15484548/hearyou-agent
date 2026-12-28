package com.hearyou.controller;

import com.hearyou.fusion.MultimodalFusionEngine;
import com.hearyou.orchestrator.ChatOrchestratorService;
import com.hearyou.redis.SlidingWindowRateLimiter;
import com.hearyou.security.OwnershipGuard;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Natural Dialogue SSE Endpoint (Reactor Flux + text/event-stream).
 * Protected by Redis+Lua Sliding Window Rate Limiter (User/IP) and Anti-IDOR OwnershipGuard.
 */
@RestController
@RequestMapping("/api/v1/chat")
@RequiredArgsConstructor
public class ChatController {

    public record ChatRequest(
            String sessionId,
            Long userId,
            Long sessionOwnerId,
            String message,
            Double audioRiskScore,
            List<Double> visualWindowScores
    ) {}

    private final ChatOrchestratorService orchestratorService;
    private final MultimodalFusionEngine fusionEngine;
    private final SlidingWindowRateLimiter rateLimiter;
    private final OwnershipGuard ownershipGuard;

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> streamChat(
            @RequestBody ChatRequest request,
            @RequestHeader(value = "X-User-Role", defaultValue = "USER") String role,
            HttpServletRequest httpRequest) {

        // 1. Anti-IDOR horizontal privilege escalation check
        if (request.sessionOwnerId() != null) {
            ownershipGuard.assertResourceOwner(request.sessionOwnerId(), request.userId(), role);
        }

        // 2. Multi-dimensional Redis+Lua Sliding Window Rate Limit (User + IP)
        String userKey = "hearyou:rl:user:" + request.userId();
        String ipKey = "hearyou:rl:ip:" + httpRequest.getRemoteAddr();
        if (!rateLimiter.tryAcquire(userKey, 20, 60_000L) || !rateLimiter.tryAcquire(ipKey, 60, 60_000L)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "请求过于频繁，请稍后再试");
        }

        // 3. Build auxiliary modality scores (frontend MediaPipe JS sliding-window smoothed visual score)
        Map<MultimodalFusionEngine.Modality, Double> aux = new EnumMap<>(MultimodalFusionEngine.Modality.class);
        if (request.audioRiskScore() != null) {
            aux.put(MultimodalFusionEngine.Modality.AUDIO, request.audioRiskScore());
        }
        if (request.visualWindowScores() != null && !request.visualWindowScores().isEmpty()) {
            double smoothedVisual = fusionEngine.smoothVisualWindow(request.visualWindowScores(), 5);
            if (smoothedVisual > 0.0) {
                aux.put(MultimodalFusionEngine.Modality.VISUAL, smoothedVisual);
            }
        }

        // 4. Execute 4-Step Orchestration Pipeline and stream tokens via SSE
        ChatOrchestratorService.ChatResponse response = orchestratorService.handleUserMessage(
                request.sessionId(),
                String.valueOf(request.userId()),
                request.message(),
                aux
        );

        String reply = response.reply();
        int chunkSize = 8;
        return Flux.range(0, (reply.length() + chunkSize - 1) / chunkSize)
                .map(i -> reply.substring(i * chunkSize, Math.min(reply.length(), (i + 1) * chunkSize)))
                .delayElements(Duration.ofMillis(20))
                .map(token -> ServerSentEvent.<String>builder()
                        .event("token")
                        .data(token)
                        .build())
                .concatWithValues(ServerSentEvent.<String>builder()
                        .event("meta")
                        .data("{\"intent\":\"" + response.intent() + "\",\"cacheHit\":" + response.cacheHit()
                                + ",\"ttftMs\":" + response.ttftMs() + "}")
                        .build());
    }
}
