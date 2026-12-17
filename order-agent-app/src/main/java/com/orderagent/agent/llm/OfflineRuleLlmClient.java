package com.orderagent.agent.llm;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic offline rule extractor used when llmMode=offline-rule or the real model is unavailable.
 */
public class OfflineRuleLlmClient implements AgentLlmClient {

    private static final Pattern YUAN = Pattern.compile("(\\d+(?:\\.\\d{1,2})?)\\s*元");
    private static final Pattern CENTS = Pattern.compile("(\\d+)\\s*分");

    @Override
    public String mode() {
        return "offline-rule";
    }

    @Override
    public String model() {
        return "offline-rule";
    }

    @Override
    public Proposal analyze(String message, String orderSummary) {
        String text = message == null ? "" : message;
        String intent;
        if (containsAny(text, "退款", "退货", "退钱", "退费")) {
            intent = "REFUND";
        } else if (containsAny(text, "物流", "快递", "发货", "到哪")) {
            intent = "LOGISTICS_QUERY";
        } else if (containsAny(text, "政策", "规则", "几天", "能退吗", "可以退吗", "拆封")) {
            intent = "POLICY_QUERY";
        } else {
            intent = "OTHER";
        }
        Long amount = extractAmount(text);
        String reason = extractReason(text);
        return new Proposal(intent, amount, reason, text, new Usage(0, 0), "offline-rule");
    }

    private Long extractAmount(String text) {
        Matcher yuan = YUAN.matcher(text);
        if (yuan.find()) {
            return new BigDecimal(yuan.group(1)).movePointRight(2).longValueExact();
        }
        Matcher cents = CENTS.matcher(text);
        if (cents.find()) {
            return Long.parseLong(cents.group(1));
        }
        return null;
    }

    private String extractReason(String text) {
        String[] parts = text.split("[，,]");
        String candidate = parts.length > 1 ? parts[parts.length - 1].trim() : text.trim();
        return candidate.isEmpty() ? text.trim() : candidate;
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
