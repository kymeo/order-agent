package com.orderagent.agent.rag.support;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion: score(doc) = sum over lists of 1 / (k + rank), ranks start at 1. Contract default k = 60.
 */
public final class RrfFusion {

    public static final int DEFAULT_K = 60;

    private RrfFusion() {
    }

    public static Map<String, Double> scores(List<String> vectorIds, List<String> keywordIds, int k) {
        if (k <= 0) {
            throw new IllegalArgumentException("RRF k must be positive");
        }
        LinkedHashMap<String, Double> accumulated = new LinkedHashMap<>();
        for (int i = 0; i < vectorIds.size(); i++) {
            accumulated.merge(vectorIds.get(i), 1.0 / (k + i + 1), Double::sum);
        }
        for (int i = 0; i < keywordIds.size(); i++) {
            accumulated.merge(keywordIds.get(i), 1.0 / (k + i + 1), Double::sum);
        }
        List<Map.Entry<String, Double>> entries = new ArrayList<>(accumulated.entrySet());
        entries.sort((left, right) -> Double.compare(right.getValue(), left.getValue()));
        LinkedHashMap<String, Double> ordered = new LinkedHashMap<>();
        for (Map.Entry<String, Double> entry : entries) {
            ordered.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(ordered);
    }

    public static List<String> fuse(List<String> vectorIds, List<String> keywordIds, int k) {
        return new ArrayList<>(scores(vectorIds, keywordIds, k).keySet());
    }
}
