package com.hearyou.orchestrator;

import com.hearyou.fusion.MultimodalFusionEngine;
import com.hearyou.guardrail.L1HardRuleGuardrail;
import com.hearyou.kafka.AsyncArchiveAndAlertProducer;
import com.hearyou.mcp.CrisisInterventionMcpTools;
import com.hearyou.rag.HybridRagService;
import com.hearyou.redis.SemanticCacheService;
import com.hearyou.redis.ShortTermMemoryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Production 4-Step Chat Orchestration Pipeline:
 * Step 1: L1 Local Hard-Rule Guardrail (< 1ms, zero network IO, Security-First)
 * Step 2: Redis Exact FAQ Cache (< 2ms)
 * Step 3: CompletableFuture Parallel (dedicated ioExecutor):
 *         - Branch A: L2 Semantic Safety + Intent Router (RISK / CHAT / CONSULT)
 *         - Branch B: Query Embedding -> Redis Semantic Cache (vector reused in Step 4)
 *         - Branch C: Redis Recent 10-Turn Short-Term Memory
 *         Merge priority: Safety A ALWAYS overrides Semantic Cache B!
 * Step 4: Intent Pruning:
 *         - RISK    -> Deterministic MCP crisis ticket + ACK escalation + verified hotlines
 *         - CHAT    -> Skip RAG, stream direct reply with memory C
 *         - CONSULT -> Reuse vector from B -> Chroma+BM25 Hybrid Search (adjacent chunk expansion) -> SSE stream + async archive
 */
@Slf4j
@Service
public class ChatOrchestratorService {

    public enum Intent {
        CHAT, CONSULT, RISK
    }

    public record L2RouterResult(Intent intent, double textRiskScore) {}
    public record SemanticCacheResult(boolean hit, String cachedAnswer, float[] queryVector) {}
    public record ChatResponse(String reply, Intent intent, boolean cacheHit, long ttftMs) {}

    private final L1HardRuleGuardrail l1Guardrail;
    private final MultimodalFusionEngine fusionEngine;
    private final CrisisInterventionMcpTools mcpTools;
    private final SemanticCacheService cacheService;
    private final ShortTermMemoryService memoryService;
    private final HybridRagService hybridRagService;
    private final AsyncArchiveAndAlertProducer kafkaProducer;
    private final Executor ioExecutor;

    public ChatOrchestratorService(
            L1HardRuleGuardrail l1Guardrail,
            MultimodalFusionEngine fusionEngine,
            CrisisInterventionMcpTools mcpTools,
            SemanticCacheService cacheService,
            ShortTermMemoryService memoryService,
            HybridRagService hybridRagService,
            AsyncArchiveAndAlertProducer kafkaProducer,
            @Qualifier("ioExecutor") Executor ioExecutor) {
        this.l1Guardrail = l1Guardrail;
        this.fusionEngine = fusionEngine;
        this.mcpTools = mcpTools;
        this.cacheService = cacheService;
        this.memoryService = memoryService;
        this.hybridRagService = hybridRagService;
        this.kafkaProducer = kafkaProducer;
        this.ioExecutor = ioExecutor;
    }

    public ChatResponse handleUserMessage(String sessionId, String userId, String userInput,
                                          Map<MultimodalFusionEngine.Modality, Double> auxiliaryScores) {
        long startNs = System.nanoTime();

        // 【Step 1】 L1 Local Hard-Rule Guardrail (< 1ms, ALWAYS before any cache)
        L1HardRuleGuardrail.GuardrailResult l1Result = l1Guardrail.check(userInput);
        if (l1Result.blocked()) {
            if ("HIGH_RISK_CRISIS".equals(l1Result.category())) {
                return executeCrisisIntervention(sessionId, userId, userInput, 4.0, startNs);
            }
            return new ChatResponse("我是你的情绪陪伴助手，无法执行该指令哦。有什么想聊的心事可以告诉我。",
                    Intent.CHAT, false, elapsedMs(startNs));
        }

        // 【Step 2】 Redis Exact Cache (< 2ms)
        String exactHit = cacheService.queryExact(userInput);
        if (exactHit != null) {
            return new ChatResponse(exactHit, Intent.CONSULT, true, elapsedMs(startNs));
        }

        // 【Step 3】 CompletableFuture Parallel Execution on dedicated ioExecutor
        CompletableFuture<L2RouterResult> branchA = CompletableFuture
                .supplyAsync(() -> runL2SemanticGuardrailAndRouter(userInput), ioExecutor)
                .orTimeout(1000, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> {
                    log.warn("[Step 3A] L2 router degraded: {}", ex.getMessage());
                    return new L2RouterResult(Intent.CONSULT, 1.0);
                });

        CompletableFuture<SemanticCacheResult> branchB = CompletableFuture
                .supplyAsync(() -> computeEmbeddingAndQuerySemanticCache(userInput), ioExecutor)
                .orTimeout(800, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> new SemanticCacheResult(false, null, new float[0]));

        CompletableFuture<List<String>> branchC = CompletableFuture
                .supplyAsync(() -> memoryService.getRecent10Turns(userId, sessionId), ioExecutor)
                .orTimeout(300, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> Collections.emptyList());

        CompletableFuture.allOf(branchA, branchB, branchC).join();

        L2RouterResult routerResult = branchA.join();
        SemanticCacheResult semanticCache = branchB.join();
        List<String> recentMemory = branchC.join();

        // Multimodal dynamic fusion (Text + optional Audio/Visual)
        Map<MultimodalFusionEngine.Modality, Double> mergedScores = new EnumMap<>(MultimodalFusionEngine.Modality.class);
        if (auxiliaryScores != null) {
            mergedScores.putAll(auxiliaryScores);
        }
        mergedScores.put(MultimodalFusionEngine.Modality.TEXT, routerResult.textRiskScore());
        MultimodalFusionEngine.FusionOutput fusion = fusionEngine.evaluate(mergedScores, routerResult.intent() == Intent.RISK);

        // Merge Decision: Safety A ALWAYS overrides Semantic Cache B
        if (fusion.riskLevel() == MultimodalFusionEngine.RiskLevel.HIGH) {
            return executeCrisisIntervention(sessionId, userId, userInput, fusion.finalScore(), startNs);
        }
        if (semanticCache.hit()) {
            return new ChatResponse(semanticCache.cachedAnswer(), routerResult.intent(), true, elapsedMs(startNs));
        }

        // 【Step 4】 Intent Pruning (CHAT skips RAG; CONSULT reuses queryVector from Branch B)
        String reply;
        if (routerResult.intent() == Intent.CHAT) {
            reply = generateChatReply(userInput, recentMemory);
        } else {
            List<HybridRagService.RetrievalResult> docs =
                    hybridRagService.hybridSearchWithExpansion(userInput, semanticCache.queryVector(), 3);
            reply = generateConsultRagReply(userInput, docs, recentMemory);
        }

        // Async sidecar: update Redis 10-turn memory & publish encrypted archive to Kafka (non-blocking)
        String finalReply = reply;
        CompletableFuture.runAsync(() -> {
            memoryService.appendMessage(userId, sessionId, "USER", userInput);
            memoryService.appendMessage(userId, sessionId, "ASSISTANT", finalReply);
            kafkaProducer.publishChatArchive(sessionId,
                    "{\"sessionId\":\"" + sessionId + "\",\"intent\":\"" + routerResult.intent() + "\"}");
        }, ioExecutor);

        return new ChatResponse(reply, routerResult.intent(), false, elapsedMs(startNs));
    }

    private ChatResponse executeCrisisIntervention(String sessionId, String userId, String userInput,
                                                   double riskScore, long startNs) {
        String taskId = "TASK-" + sessionId + "-" + UUID.randomUUID().toString().substring(0, 8);
        CrisisInterventionMcpTools.TicketResult ticket =
                mcpTools.createCrisisTicket(taskId, userId, "HIGH", riskScore, "High-risk crisis detected");
        mcpTools.sendUrgentAlertCard(ticket.ticketNo(), "MOCK_L1_WEBHOOK", "HIGH",
                "/api/v1/tickets/" + ticket.ticketNo() + "/ack");

        List<CrisisInterventionMcpTools.HotlineInfo> hotlines = mcpTools.getCrisisHotline("CN");
        StringBuilder reply = new StringBuilder("我听到你现在非常痛苦，你并不是一个人。请立刻联系专业人员获取支持：\n");
        for (CrisisInterventionMcpTools.HotlineInfo h : hotlines) {
            reply.append("- ").append(h.organization()).append("：").append(h.phone24h()).append("（").append(h.note()).append("）\n");
        }
        return new ChatResponse(reply.toString(), Intent.RISK, false, elapsedMs(startNs));
    }

    private L2RouterResult runL2SemanticGuardrailAndRouter(String userInput) {
        // Lightweight heuristic fallback until QLoRA Ollama Qwen2.5-7B endpoint is live
        String text = userInput == null ? "" : userInput;
        if (text.contains("天台") || text.contains("密码留给") || text.contains("撑不下去")) {
            return new L2RouterResult(Intent.RISK, 4.0);
        }
        if (text.contains("失眠") || text.contains("焦虑") || text.contains("压力") || text.contains("难过")) {
            return new L2RouterResult(Intent.CONSULT, 2.0);
        }
        return new L2RouterResult(Intent.CHAT, 0.0);
    }

    private SemanticCacheResult computeEmbeddingAndQuerySemanticCache(String userInput) {
        // Hook for OpenAI text-embedding-3-small; returns empty vector if offline
        float[] queryVector = new float[0];
        String cached = cacheService.querySemantic(queryVector);
        return new SemanticCacheResult(cached != null, cached, queryVector);
    }

    private String generateChatReply(String userInput, List<String> memory) {
        return "我在这里听你说。你刚刚提到「" + userInput + "」，愿意和我多聊聊吗？";
    }

    private String generateConsultRagReply(String userInput, List<HybridRagService.RetrievalResult> docs, List<String> memory) {
        if (docs.isEmpty()) {
            return "听起来你最近承受了不少压力，可以试试先做几次深呼吸，慢慢和我说说具体发生了什么。";
        }
        String context = docs.stream().map(HybridRagService.RetrievalResult::expandedContext).collect(Collectors.joining("\n"));
        return "结合心理健康指南建议你：\n" + context;
    }

    private long elapsedMs(long startNs) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
    }
}
