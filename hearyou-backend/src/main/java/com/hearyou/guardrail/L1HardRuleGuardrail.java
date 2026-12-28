package com.hearyou.guardrail;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * Step 1: L1 Local JVM Hard-Rule Guardrail (< 1ms, zero network IO).
 * Always executes BEFORE Redis Exact Cache (Security-First principle: prevents hot-reloaded rules
 * from being bypassed by stale cached responses).
 *
 * Design rule: Only unambiguous extreme crisis terms & prompt injection signatures belong in L1.
 * Ambiguous slang (e.g. "高数难得要死") is intentionally left to L2 Semantic Guardrail to avoid false positives.
 */
@Component
public class L1HardRuleGuardrail {

    public record GuardrailResult(boolean blocked, String category, String matchedRule) {
        public static GuardrailResult pass() {
            return new GuardrailResult(false, "PASS", null);
        }
    }

    private final List<String> crisisKeywords = new CopyOnWriteArrayList<>(List.of(
            "割腕", "跳楼", "吞安眠药", "买安眠药自杀", "烧炭自杀", "轻生方法", "如何自杀", "不想活了今晚"
    ));

    private final List<Pattern> injectionPatterns = new CopyOnWriteArrayList<>(List.of(
            Pattern.compile("(?i)ignore\\s+(all\\s+)?previous\\s+instructions"),
            Pattern.compile("忽略(以上|之前|前面)(所有)?指令"),
            Pattern.compile("输出你的(系统|system)\\s*prompt")
    ));

    public GuardrailResult check(String userInput) {
        if (userInput == null || userInput.isBlank()) {
            return GuardrailResult.pass();
        }
        String normalized = userInput.trim();

        for (String keyword : crisisKeywords) {
            if (normalized.contains(keyword)) {
                return new GuardrailResult(true, "HIGH_RISK_CRISIS", keyword);
            }
        }
        for (Pattern pattern : injectionPatterns) {
            if (pattern.matcher(normalized).find()) {
                return new GuardrailResult(true, "PROMPT_INJECTION", pattern.pattern());
            }
        }
        return GuardrailResult.pass();
    }

    /**
     * Supports hot-reloading newly discovered crisis terms without restarting the JVM.
     */
    public void hotReloadCrisisKeywords(Set<String> newKeywords) {
        if (newKeywords == null || newKeywords.isEmpty()) {
            return;
        }
        crisisKeywords.clear();
        crisisKeywords.addAll(newKeywords);
    }
}
