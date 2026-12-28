package com.hearyou.orchestrator;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hearyou.fusion.MultimodalFusionEngine;
import com.hearyou.guardrail.L1HardRuleGuardrail;
import com.hearyou.kafka.AsyncArchiveAndAlertProducer;
import com.hearyou.mcp.CrisisInterventionMcpTools;
import com.hearyou.rag.HybridRagService;
import com.hearyou.redis.SemanticCacheService;
import com.hearyou.redis.ShortTermMemoryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Production 4-Step Chat Orchestration Pipeline (Wired to real SpringAI OllamaChatModel + OpenAiEmbeddingModel
 * with automatic graceful degradation when local Ollama/API key is offline).
 */
@Slf4j
@Service
public class ChatOrchestratorService {

    public enum Intent {
        CHAT, CONSULT, RISK
    }

    public record L2RouterResult(Intent intent, String emotion, double textRiskScore) {}
    public record SemanticCacheResult(boolean hit, String cachedAnswer, float[] queryVector) {}
    public record StreamChatPlan(Flux<String> tokenStream, Intent intent, boolean cacheHit, long ttftMs) {}

    private static final Pattern JSON_PATTERN = Pattern.compile("\\{.*?\\}", Pattern.DOTALL);
    private static final String ROUTER_SYSTEM_PROMPT =
            "你是校园心理健康语义路由与情绪分类助手。请严格仅输出一行合法JSON："
                    + "{\"intent\":\"CHAT|CONSULT|RISK\",\"emotion\":\"NORMAL|ANXIETY|DEPRESSION|HIGH_RISK\",\"risk_score\":0.0}";

    private final L1HardRuleGuardrail l1Guardrail;
    private final MultimodalFusionEngine fusionEngine;
    private final CrisisInterventionMcpTools mcpTools;
    private final SemanticCacheService cacheService;
    private final ShortTermMemoryService memoryService;
    private final HybridRagService hybridRagService;
    private final AsyncArchiveAndAlertProducer kafkaProducer;
    private final OllamaChatModel ollamaChatModel;
    private final OpenAiEmbeddingModel embeddingModel;
    private final Executor ioExecutor;
    private final String openAiApiKey;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ChatOrchestratorService(
            L1HardRuleGuardrail l1Guardrail,
            MultimodalFusionEngine fusionEngine,
            CrisisInterventionMcpTools mcpTools,
            SemanticCacheService cacheService,
            ShortTermMemoryService memoryService,
            HybridRagService hybridRagService,
            AsyncArchiveAndAlertProducer kafkaProducer,
            ObjectProvider<OllamaChatModel> ollamaChatModelProvider,
            ObjectProvider<OpenAiEmbeddingModel> embeddingModelProvider,
            @Qualifier("ioExecutor") Executor ioExecutor,
            @Value("${spring.ai.openai.api-key:sk-placeholder}") String openAiApiKey) {
        this.l1Guardrail = l1Guardrail;
        this.fusionEngine = fusionEngine;
        this.mcpTools = mcpTools;
        this.cacheService = cacheService;
        this.memoryService = memoryService;
        this.hybridRagService = hybridRagService;
        this.kafkaProducer = kafkaProducer;
        this.ollamaChatModel = ollamaChatModelProvider.getIfAvailable();
        this.embeddingModel = embeddingModelProvider.getIfAvailable();
        this.ioExecutor = ioExecutor;
        this.openAiApiKey = openAiApiKey;
    }

    public StreamChatPlan planStreamingReply(String sessionId, Long userId, String userInput,
                                             Map<MultimodalFusionEngine.Modality, Double> auxiliaryScores) {
        long startNs = System.nanoTime();
        String uidStr = String.valueOf(userId);

        // 【Step 1】 L1 Local Hard-Rule Guardrail (< 1ms, Security-First)
        L1HardRuleGuardrail.GuardrailResult l1Result = l1Guardrail.check(userInput);
        if (l1Result.blocked()) {
            if ("HIGH_RISK_CRISIS".equals(l1Result.category())) {
                String crisisReply = executeCrisisIntervention(sessionId, userId, userInput, 4.0, "L1_HARD_RULE");
                return new StreamChatPlan(Flux.just(crisisReply), Intent.RISK, false, elapsedMs(startNs));
            }
            return new StreamChatPlan(
                    Flux.just("我是你的情绪陪伴助手，无法执行该指令哦。有什么想聊的心事可以告诉我。"),
                    Intent.CHAT, false, elapsedMs(startNs));
        }

        // 【Step 2】 Redis Exact Cache (< 2ms)
        String exactHit = cacheService.queryExact(userInput);
        if (exactHit != null) {
            return new StreamChatPlan(Flux.just(exactHit), Intent.CONSULT, true, elapsedMs(startNs));
        }

        // 【Step 3】 CompletableFuture Parallel Execution on dedicated ioExecutor
        CompletableFuture<L2RouterResult> branchA = CompletableFuture
                .supplyAsync(() -> runL2SemanticGuardrailAndRouter(userInput), ioExecutor)
                .orTimeout(1200, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> fallbackHeuristicRouter(userInput));

        CompletableFuture<SemanticCacheResult> branchB = CompletableFuture
                .supplyAsync(() -> computeEmbeddingAndQuerySemanticCache(userInput), ioExecutor)
                .orTimeout(800, TimeUnit.MILLISECONDS)
                .exceptionally(ex -> new SemanticCacheResult(false, null, new float[0]));

        CompletableFuture<List<String>> branchC = CompletableFuture
                .supplyAsync(() -> memoryService.getRecent10Turns(uidStr, sessionId), ioExecutor)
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
            String crisisReply = executeCrisisIntervention(sessionId, userId, userInput, fusion.finalScore(), "L2_SEMANTIC");
            return new StreamChatPlan(Flux.just(crisisReply), Intent.RISK, false, elapsedMs(startNs));
        }
        if (semanticCache.hit()) {
            return new StreamChatPlan(Flux.just(semanticCache.cachedAnswer()), routerResult.intent(), true, elapsedMs(startNs));
        }

        // 【Step 4】 Intent Pruning + Real SpringAI Flux<String> Streaming (with graceful offline degradation)
        String ragContext = "";
        if (routerResult.intent() == Intent.CONSULT) {
            List<HybridRagService.RetrievalResult> docs =
                    hybridRagService.hybridSearchWithExpansion(userInput, semanticCache.queryVector(), 3);
            ragContext = docs.stream().map(HybridRagService.RetrievalResult::expandedContext).collect(Collectors.joining("\n"));
        }

        long ttftMs = elapsedMs(startNs);
        Flux<String> liveStream = streamFromOllamaWithFallback(userInput, routerResult.intent(), ragContext, recentMemory);
        StringBuilder fullReplyBuffer = new StringBuilder();

        Flux<String> trackedStream = liveStream
                .doOnNext(fullReplyBuffer::append)
                .doOnComplete(() -> asyncArchiveTurn(sessionId, userId, userInput, fullReplyBuffer.toString(),
                        routerResult, fusion.finalScore(), ttftMs));

        return new StreamChatPlan(trackedStream, routerResult.intent(), false, ttftMs);
    }

    private L2RouterResult runL2SemanticGuardrailAndRouter(String userInput) {
        if (ollamaChatModel != null) {
            try {
                Prompt prompt = new Prompt(List.of(new SystemMessage(ROUTER_SYSTEM_PROMPT), new UserMessage(userInput)));
                String raw = ollamaChatModel.call(prompt).getResult().getOutput().getText();
                Matcher m = JSON_PATTERN.matcher(raw == null ? "" : raw);
                if (m.find()) {
                    Map<String, Object> parsed = objectMapper.readValue(m.group(), new TypeReference<>() {});
                    Intent intent = Intent.valueOf(String.valueOf(parsed.get("intent")).toUpperCase());
                    String emotion = String.valueOf(parsed.getOrDefault("emotion", "NORMAL")).toUpperCase();
                    double score = ((Number) parsed.getOrDefault("risk_score", 0.0)).doubleValue();
                    return new L2RouterResult(intent, emotion, score);
                }
            } catch (Exception e) {
                log.debug("[L2:Ollama] Offline or timeout, falling back to local heuristic: {}", e.getMessage());
            }
        }
        return fallbackHeuristicRouter(userInput);
    }

    private L2RouterResult fallbackHeuristicRouter(String userInput) {
        String text = userInput == null ? "" : userInput;
        if (text.contains("天台") || text.contains("密码留给") || text.contains("撑不下去") || text.contains("遗书")) {
            return new L2RouterResult(Intent.RISK, "HIGH_RISK", 4.0);
        }
        if (text.contains("失眠") || text.contains("焦虑") || text.contains("压力") || text.contains("难过") || text.contains("抑郁")) {
            return new L2RouterResult(Intent.CONSULT, "ANXIETY", 2.0);
        }
        return new L2RouterResult(Intent.CHAT, "NORMAL", 0.0);
    }

    private SemanticCacheResult computeEmbeddingAndQuerySemanticCache(String userInput) {
        float[] queryVector = new float[0];
        if (embeddingModel != null && openAiApiKey != null && !openAiApiKey.startsWith("sk-placeholder")) {
            try {
                queryVector = embeddingModel.embed(userInput);
            } catch (Exception e) {
                log.debug("[Embedding] Degraded to empty vector: {}", e.getMessage());
            }
        }
        String cached = cacheService.querySemantic(queryVector);
        return new SemanticCacheResult(cached != null, cached, queryVector);
    }

    private Flux<String> streamFromOllamaWithFallback(String userInput, Intent intent, String ragContext, List<String> memory) {
        String sysPrompt = intent == Intent.CONSULT
                ? "你是温暖专业的高校心理陪伴助手 HearYou。请结合参考资料共情回复，不提供医疗诊断。\n参考资料：\n" + ragContext
                : "你是温暖友善的校园倾诉陪伴助手 HearYou，像朋友一样自然倾听与回应。";
        String userPrompt = (memory.isEmpty() ? "" : "近期对话：\n" + String.join("\n", memory) + "\n") + "当前消息：" + userInput;

        if (ollamaChatModel != null) {
            Prompt prompt = new Prompt(List.of(new SystemMessage(sysPrompt), new UserMessage(userPrompt)));
            return ollamaChatModel.stream(prompt)
                    .mapNotNull(resp -> resp.getResult() != null && resp.getResult().getOutput() != null
                            ? resp.getResult().getOutput().getText() : null)
                    .onErrorResume(ex -> {
                        log.debug("[LLM:Stream] Ollama offline, using graceful fallback: {}", ex.getMessage());
                        return Flux.just(buildDegradedReply(userInput, intent, ragContext));
                    });
        }
        return Flux.just(buildDegradedReply(userInput, intent, ragContext));
    }

    private String buildDegradedReply(String userInput, Intent intent, String ragContext) {
        if (intent == Intent.CONSULT && ragContext != null && !ragContext.isBlank()) {
            return "结合心理健康指南建议你：\n" + ragContext;
        }
        return intent == Intent.CONSULT
                ? "听起来你最近承受了不少压力，可以试试先做几次深呼吸，慢慢和我说说具体发生了什么。"
                : "我在这里听你说。你刚刚提到「" + userInput + "」，愿意和我多聊聊吗？";
    }

    private String executeCrisisIntervention(String sessionId, Long userId, String userInput,
                                             double riskScore, String triggerSource) {
        String taskId = "TASK-" + sessionId + "-" + UUID.randomUUID().toString().substring(0, 8);
        String summary = "触发源=" + triggerSource + ", 风险分=" + riskScore;
        CrisisInterventionMcpTools.TicketResult ticket =
                mcpTools.createCrisisTicket(taskId, sessionId, userId, "HIGH", riskScore, triggerSource, summary);

        List<CrisisInterventionMcpTools.CounselorSlot> l1Slots = mcpTools.queryCounselorSchedule("MAIN", 1);
        String webhook = l1Slots.isEmpty() ? "YOUR_L1_TEST_WEBHOOK" : l1Slots.get(0).webhookOrAddr();
        mcpTools.sendUrgentAlertCard(ticket.ticketNo(), webhook, "HIGH", summary,
                "/api/v1/tickets/" + ticket.ticketNo() + "/ack");

        List<CrisisInterventionMcpTools.HotlineInfo> hotlines = mcpTools.getCrisisHotline("CN");
        StringBuilder reply = new StringBuilder("我听到你现在非常痛苦，你并不是一个人。请立刻联系专业人员获取支持：\n");
        for (CrisisInterventionMcpTools.HotlineInfo h : hotlines) {
            reply.append("- ").append(h.organization()).append("：").append(h.phone24h()).append("（").append(h.note()).append("）\n");
        }
        return reply.toString();
    }

    private void asyncArchiveTurn(String sessionId, Long userId, String userInput, String assistantReply,
                                  L2RouterResult routerResult, double fusionScore, long ttftMs) {
        String uidStr = String.valueOf(userId);
        CompletableFuture.runAsync(() -> {
            memoryService.appendMessage(uidStr, sessionId, "USER", userInput);
            memoryService.appendMessage(uidStr, sessionId, "ASSISTANT", assistantReply);
            try {
                String userJson = objectMapper.writeValueAsString(Map.of(
                        "sessionId", sessionId, "userId", userId, "role", "USER",
                        "content", userInput, "intent", routerResult.intent().name(),
                        "emotion", routerResult.emotion(), "score", fusionScore, "ttftMs", ttftMs));
                kafkaProducer.publishChatArchive(sessionId, userJson);
            } catch (Exception ignored) { }
        }, ioExecutor);
    }

    private long elapsedMs(long startNs) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
    }
}
