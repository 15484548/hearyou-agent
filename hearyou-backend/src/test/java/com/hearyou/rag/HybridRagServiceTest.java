package com.hearyou.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HybridRagServiceTest {

    @Test
    void shouldPerformHybridSearchAndExpandAdjacentChunks() {
        HybridRagService rag = new HybridRagService();
        rag.ingestChunks(List.of(
                new HybridRagService.KnowledgeChunk("doc-sleep", 0, "【前文】长期失眠往往与睡前焦虑和交感神经兴奋有关。", new float[]{0.1f, 0.2f, 0.9f}),
                new HybridRagService.KnowledgeChunk("doc-sleep", 1, "【核心方法】4-7-8呼吸法可以快速激活副交感神经，缓解失眠焦虑。", new float[]{0.95f, 0.1f, 0.05f}),
                new HybridRagService.KnowledgeChunk("doc-sleep", 2, "【后文】如果连续两周严重失眠，建议预约学校心理咨询或睡眠门诊。", new float[]{0.2f, 0.8f, 0.1f})
        ));

        // Reuse query vector aligned with chunk 1
        float[] reusedQueryVector = new float[]{0.96f, 0.1f, 0.04f};
        List<HybridRagService.RetrievalResult> results = rag.hybridSearchWithExpansion("失眠焦虑怎么办", reusedQueryVector, 1);

        assertEquals(1, results.size());
        HybridRagService.RetrievalResult top = results.get(0);
        assertEquals(1, top.hitIndex());
        assertTrue(top.expandedContext().contains("【前文】"), "Should include chunk_{i-1}");
        assertTrue(top.expandedContext().contains("【核心方法】"), "Should include hit chunk_i");
        assertTrue(top.expandedContext().contains("【后文】"), "Should include chunk_{i+1}");
    }
}
