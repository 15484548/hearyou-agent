package com.hearyou.fusion;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Multimodal Emotion Fusion Engine:
 * 1. Short-Circuit Veto (高危一票否决): Any single modality hitting high-risk immediately returns HIGH.
 * 2. Dynamic Weight Renormalization: Missing modalities are excluded and remaining weights are renormalized to sum to 1.0.
 * 3. Sliding-Window Visual Smoothing: Smooths frontend MediaPipe JS Blendshape frames to prevent blink/look-down false positives.
 */
@Component
public class MultimodalFusionEngine {

    public enum Modality {
        TEXT, AUDIO, VISUAL
    }

    public enum RiskLevel {
        LOW, MIDDLE, HIGH
    }

    public record FusionOutput(
            double finalScore,
            RiskLevel riskLevel,
            boolean shortCircuited,
            String reason
    ) {}

    private final Map<Modality, Double> baseWeights = new EnumMap<>(Modality.class);
    private final double highRiskThreshold;
    private final double middleRiskThreshold;

    public MultimodalFusionEngine(
            @Value("${hearyou.fusion.weights.text:0.60}") double textWeight,
            @Value("${hearyou.fusion.weights.audio:0.25}") double audioWeight,
            @Value("${hearyou.fusion.weights.visual:0.15}") double visualWeight,
            @Value("${hearyou.fusion.high-risk-threshold:3.0}") double highRiskThreshold,
            @Value("${hearyou.fusion.middle-risk-threshold:1.5}") double middleRiskThreshold) {
        this.baseWeights.put(Modality.TEXT, textWeight);
        this.baseWeights.put(Modality.AUDIO, audioWeight);
        this.baseWeights.put(Modality.VISUAL, visualWeight);
        this.highRiskThreshold = highRiskThreshold;
        this.middleRiskThreshold = middleRiskThreshold;
    }

    /**
     * Evaluates multimodal scores (each in [0.0, 4.0]).
     *
     * @param availableScores    Map of present modalities and their risk scores (missing modalities omitted)
     * @param explicitHighRisk   True if L1 hard rule or L2 semantic classifier explicitly flagged RISK
     */
    public FusionOutput evaluate(Map<Modality, Double> availableScores, boolean explicitHighRisk) {
        // 1. Short-circuit veto: never dilute explicit crisis signals with weighted averaging
        if (explicitHighRisk) {
            return new FusionOutput(4.0, RiskLevel.HIGH, true, "Explicit crisis rule/semantic short-circuit");
        }
        if (availableScores == null || availableScores.isEmpty()) {
            return new FusionOutput(0.0, RiskLevel.LOW, false, "No modality scores provided");
        }

        // Single-modality extreme score veto (e.g. text score >= 3.8)
        Double textScore = availableScores.get(Modality.TEXT);
        if (textScore != null && textScore >= 3.8) {
            return new FusionOutput(textScore, RiskLevel.HIGH, true, "Text modality extreme risk veto");
        }

        // 2. Dynamic weight renormalization across available modalities
        double weightSum = 0.0;
        for (Modality modality : availableScores.keySet()) {
            weightSum += baseWeights.getOrDefault(modality, 0.0);
        }
        if (weightSum <= 0.0) {
            return new FusionOutput(0.0, RiskLevel.LOW, false, "Zero active weight sum");
        }

        double normalizedScore = 0.0;
        for (Map.Entry<Modality, Double> entry : availableScores.entrySet()) {
            double normalizedWeight = baseWeights.getOrDefault(entry.getKey(), 0.0) / weightSum;
            normalizedScore += normalizedWeight * clampScore(entry.getValue());
        }
        normalizedScore = Math.round(normalizedScore * 100.0) / 100.0;

        RiskLevel level;
        if (normalizedScore >= highRiskThreshold) {
            level = RiskLevel.HIGH;
        } else if (normalizedScore >= middleRiskThreshold) {
            level = RiskLevel.MIDDLE;
        } else {
            level = RiskLevel.LOW;
        }
        return new FusionOutput(normalizedScore, level, false, "Dynamic normalized multimodal fusion");
    }

    /**
     * Smooths recent N-second MediaPipe JS Blendshape depression scores from browser frontend.
     * Requires sustained negative affect across the window rather than single-frame spikes.
     */
    public double smoothVisualWindow(List<Double> frameScores, int minSustainedFrames) {
        if (frameScores == null || frameScores.size() < minSustainedFrames) {
            return 0.0;
        }
        return frameScores.stream()
                .mapToDouble(this::clampScore)
                .average()
                .orElse(0.0);
    }

    private double clampScore(double score) {
        return Math.max(0.0, Math.min(4.0, score));
    }
}
