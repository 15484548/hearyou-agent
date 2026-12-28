package com.hearyou.rag;

import com.hearyou.redis.SemanticCacheService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * Hybrid RAG Retrieval Service (aligned with MindBridge baseline + vector reuse optimization):
 * 1. Hybrid Scoring: 0.6 Vector Similarity (reusing Step 3B queryVector) + 0.4 Keyword/BM25 Match
 * 2. Adjacent Chunk Expansion: When chunk_i hits, automatically expands [chunk_{i-1}, chunk_i, chunk_{i+1}]
 *    to preserve full psychological counseling context across <=512-token splits.
 * 3. Graceful Degradation: Falls back to empty context if Chroma/vector store is unavailable.
 */
@Slf4j
@Service
public class HybridRagService {

    public record KnowledgeChunk(String docId, int chunkIndex, String content, float[] embedding) {}
    public record RetrievalResult(String docId, int hitIndex, double hybridScore, String expandedContext) {}

    private static final double VECTOR_WEIGHT = 0.6;
    private static final double KEYWORD_WEIGHT = 0.4;

    // Local in-memory store for fast unit/red-team verification; backed by Chroma HTTP API in full deployment
    private final List<KnowledgeChunk> chunkStore = new CopyOnWriteArrayList<>();

    public void ingestChunks(List<KnowledgeChunk> chunks) {
        if (chunks != null) {
            chunkStore.addAll(chunks);
        }
    }

    /**
     * Performs hybrid retrieval (reusing pre-computed queryVector from Step 3B) and adjacent chunk expansion.
     */
    public List<RetrievalResult> hybridSearchWithExpansion(String query, float[] reusedQueryVector, int topK) {
        if (chunkStore.isEmpty() || query == null || query.isBlank()) {
            return Collections.emptyList();
        }
        Set<String> queryTerms = tokenize(query);

        List<Map.Entry<KnowledgeChunk, Double>> scored = new ArrayList<>();
        for (KnowledgeChunk chunk : chunkStore) {
            double vecSim = (reusedQueryVector != null && reusedQueryVector.length > 0 && chunk.embedding() != null)
                    ? Math.max(0.0, SemanticCacheService.cosineSimilarity(reusedQueryVector, chunk.embedding()))
                    : 0.0;
            double kwScore = computeKeywordOverlap(queryTerms, chunk.content());
            double hybrid = (reusedQueryVector != null && reusedQueryVector.length > 0)
                    ? VECTOR_WEIGHT * vecSim + KEYWORD_WEIGHT * kwScore
                    : kwScore;
            if (hybrid > 0.0) {
                scored.add(Map.entry(chunk, hybrid));
            }
        }

        scored.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));

        List<RetrievalResult> results = new ArrayList<>();
        Set<String> seenWindows = new HashSet<>();
        for (Map.Entry<KnowledgeChunk, Double> entry : scored) {
            if (results.size() >= topK) {
                break;
            }
            KnowledgeChunk hit = entry.getKey();
            String windowKey = hit.docId() + ":" + hit.chunkIndex();
            if (!seenWindows.add(windowKey)) {
                continue;
            }
            String expanded = expandAdjacentChunks(hit.docId(), hit.chunkIndex());
            results.add(new RetrievalResult(hit.docId(), hit.chunkIndex(),
                    Math.round(entry.getValue() * 1000.0) / 1000.0, expanded));
        }
        return results;
    }

    /**
     * Adjacent 2-3 chunk context expansion: returns chunk_{i-1} + chunk_i + chunk_{i+1} from the same document.
     */
    private String expandAdjacentChunks(String docId, int centerIndex) {
        return chunkStore.stream()
                .filter(c -> c.docId().equals(docId) && Math.abs(c.chunkIndex() - centerIndex) <= 1)
                .sorted(Comparator.comparingInt(KnowledgeChunk::chunkIndex))
                .map(KnowledgeChunk::content)
                .collect(Collectors.joining("\n"));
    }

    private Set<String> tokenize(String text) {
        Set<String> tokens = new HashSet<>();
        String cleaned = text.toLowerCase(Locale.ROOT).replaceAll("[\\p{Punct}\\s]+", " ").trim();
        for (String word : cleaned.split("\\s+")) {
            if (!word.isEmpty()) {
                tokens.add(word);
                // Also add Chinese 2-gram tokens for lightweight BM25-like matching
                for (int i = 0; i < word.length() - 1; i++) {
                    tokens.add(word.substring(i, i + 2));
                }
            }
        }
        return tokens;
    }

    private double computeKeywordOverlap(Set<String> queryTerms, String content) {
        if (queryTerms.isEmpty() || content == null || content.isEmpty()) {
            return 0.0;
        }
        String lower = content.toLowerCase(Locale.ROOT);
        long hits = queryTerms.stream().filter(lower::contains).count();
        return (double) hits / queryTerms.size();
    }
}
