package com.hearyou.controller;

import com.hearyou.fusion.MultimodalFusionEngine;
import com.hearyou.orchestrator.ChatOrchestratorService;
import com.hearyou.redis.SlidingWindowRateLimiter;
import com.hearyou.security.JwtTokenService;
import com.hearyou.security.OwnershipGuard;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Natural Dialogue SSE Endpoint (True Reactor Flux<String> streaming from SpringAI OllamaChatModel).
 * Security: Extracts authenticated userId & role strictly from server-signed JWT (never trusts spoofable headers).
 */
@RestController
@RequestMapping("/api/v1/chat")
@RequiredArgsConstructor
public class ChatController {

    public record ChatRequest(
            String sessionId,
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
            Authentication authentication,
            HttpServletRequest httpRequest) {

        JwtTokenService.TokenClaims claims = (JwtTokenService.TokenClaims) authentication.getPrincipal();
        Long currentUserId = claims.userId();
        String currentRole = claims.role();

        // 1. True Anti-IDOR check using server-verified JWT identity
        if (request.sessionOwnerId() != null) {
            ownershipGuard.assertResourceOwner(request.sessionOwnerId(), currentUserId, currentRole);
        }

        // 2. Multi-dimensional Redis+Lua Sliding Window Rate Limit (User + IP)
        String userKey = "hearyou:rl:user:" + currentUserId;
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

        // 4. Execute 4-Step Pipeline and stream true LLM Flux<String> tokens via SSE
        ChatOrchestratorService.StreamChatPlan plan = orchestratorService.planStreamingReply(
                request.sessionId(), currentUserId, request.message(), aux);

        return plan.tokenStream()
                .map(token -> ServerSentEvent.<String>builder().event("token").data(token).build())
                .concatWithValues(ServerSentEvent.<String>builder()
                        .event("meta")
                        .data("{\"intent\":\"" + plan.intent() + "\",\"cacheHit\":" + plan.cacheHit()
                                + ",\"ttftMs\":" + plan.ttftMs() + "}")
                        .build());
    }
}
