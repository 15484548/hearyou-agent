package com.hearyou.redis;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SemanticCacheServiceTest {

    @Test
    void shouldHitSemanticCacheWhenCosineSimilarityExceedsThreshold() {
        SemanticCacheService cache = new SemanticCacheService(null);
        cache.putSemantic("考前失眠怎么办", new float[]{0.9f, 0.4f, 0.1f}, "试试4-7-8呼吸法放松身心。");

        // Very similar vector (cos > 0.99)
        String hit = cache.querySemantic(new float[]{0.89f, 0.41f, 0.11f});
        assertEquals("试试4-7-8呼吸法放松身心。", hit);

        // Unrelated vector
        String miss = cache.querySemantic(new float[]{0.0f, 0.1f, 0.99f});
        assertNull(miss);
    }
}
