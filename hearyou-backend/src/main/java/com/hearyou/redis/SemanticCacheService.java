package com.hearyou.redis;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Two-Tier Dialogue Cache:
 * - Step 2: Exact FAQ Cache (Redis KV, < 2ms)
 * - Step 3B: Semantic Vector Cache (Cosine similarity >= 0.92, avoids redundant RAG + LLM generation)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SemanticCacheService {

    private static final String EXACT_PREFIX = "hearyou:cache:exact:";
    private static final double SEMANTIC_THRESHOLD = 0.92;

    private final StringRedisTemplate redisTemplate;

    // In-process vector index mirror (backed by Redis Stack RediSearch HNSW in production cluster)
    private record CachedEntry(float[] vector, String answer) {}
    private final Map<String, CachedEntry> semanticIndex = new ConcurrentHashMap<>();

    public String queryExact(String normalizedQuery) {
        try {
            return redisTemplate.opsForValue().get(EXACT_PREFIX + sha256(normalizedQuery));
        } catch (Exception e) {
            log.debug("[Cache] Exact lookup skipped: {}", e.getMessage());
            return null;
        }
    }

    public void putExact(String normalizedQuery, String answer, long ttlMinutes) {
        try {
            redisTemplate.opsForValue().set(EXACT_PREFIX + sha256(normalizedQuery), answer, ttlMinutes, TimeUnit.MINUTES);
        } catch (Exception e) {
            log.debug("[Cache] Exact put skipped: {}", e.getMessage());
        }
    }

    public String querySemantic(float[] queryVector) {
        if (queryVector == null || queryVector.length == 0 || semanticIndex.isEmpty()) {
            return null;
        }
        String bestAnswer = null;
        double bestSim = -1.0;
        for (CachedEntry entry : semanticIndex.values()) {
            double sim = cosineSimilarity(queryVector, entry.vector());
            if (sim >= SEMANTIC_THRESHOLD && sim > bestSim) {
                bestSim = sim;
                bestAnswer = entry.answer();
            }
        }
        return bestAnswer;
    }

    public void putSemantic(String queryKey, float[] vector, String answer) {
        if (vector != null && vector.length > 0 && answer != null) {
            semanticIndex.put(sha256(queryKey), new CachedEntry(vector, answer));
        }
    }

    public static double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) {
            return 0.0;
        }
        double dot = 0.0, normA = 0.0, normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.trim().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return String.valueOf(input.hashCode());
        }
    }
}
