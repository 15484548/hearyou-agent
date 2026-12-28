package com.hearyou.fusion;

import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MultimodalFusionEngineTest {

    private final MultimodalFusionEngine engine = new MultimodalFusionEngine(0.60, 0.25, 0.15, 3.0, 1.5);

    @Test
    void pureTextHighRiskShouldNeverBeDiluted() {
        Map<MultimodalFusionEngine.Modality, Double> scores = new EnumMap<>(MultimodalFusionEngine.Modality.class);
        scores.put(MultimodalFusionEngine.Modality.TEXT, 4.0);

        MultimodalFusionEngine.FusionOutput output = engine.evaluate(scores, false);
        assertEquals(MultimodalFusionEngine.RiskLevel.HIGH, output.riskLevel());
        assertTrue(output.shortCircuited());
        assertEquals(4.0, output.finalScore());
    }

    @Test
    void missingVisualModalityShouldRenormalizeRemainingWeights() {
        // TEXT=3.0 (0.60), AUDIO=2.0 (0.25) -> weightSum=0.85 -> (0.60/0.85)*3 + (0.25/0.85)*2 = 2.71
        Map<MultimodalFusionEngine.Modality, Double> scores = new EnumMap<>(MultimodalFusionEngine.Modality.class);
        scores.put(MultimodalFusionEngine.Modality.TEXT, 3.0);
        scores.put(MultimodalFusionEngine.Modality.AUDIO, 2.0);

        MultimodalFusionEngine.FusionOutput output = engine.evaluate(scores, false);
        assertEquals(2.71, output.finalScore(), 0.01);
        assertEquals(MultimodalFusionEngine.RiskLevel.MIDDLE, output.riskLevel());
        assertFalse(output.shortCircuited());
    }

    @Test
    void visualSlidingWindowShouldIgnoreBriefSpikes() {
        double score = engine.smoothVisualWindow(List.of(3.5, 3.2), 5);
        assertEquals(0.0, score, "Fewer frames than minSustainedFrames should return 0.0");

        double sustained = engine.smoothVisualWindow(List.of(2.5, 3.0, 2.8, 3.2, 3.0), 5);
        assertEquals(2.9, sustained, 0.01);
    }
}
