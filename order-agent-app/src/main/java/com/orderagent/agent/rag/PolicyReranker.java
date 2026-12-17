package com.orderagent.agent.rag;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Deterministic post-RRF reranker: blends normalised fusion score with query-term coverage (title tokens counted twice).
 */
@Component
public class PolicyReranker {

    private static final double RRF_WEIGHT = 0.7;
    private static final double COVERAGE_WEIGHT = 0.3;

    public record Candidate(String clauseId, String title, String content, double fusedScore) {
    }

    public record Scored(String clauseId, double score) {
    }

    public List<Scored> rerank(String query, List<Candidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Set<String> queryTokens = new LinkedHashSet<>(PolicyTextTokenizer.tokens(query));
        double maxFused = 0;
        for (Candidate candidate : candidates) {
            maxFused = Math.max(maxFused, candidate.fusedScore());
        }
        List<Scored> scored = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) {
            double coverage = 0;
            if (!queryTokens.isEmpty()) {
                Set<String> documentTokens = new HashSet<>(PolicyTextTokenizer.tokens(
                        candidate.title() + " " + candidate.title() + " " + candidate.content()));
                long matched = queryTokens.stream().filter(documentTokens::contains).count();
                coverage = (double) matched / queryTokens.size();
            }
            double normalisedFused = maxFused > 0 ? candidate.fusedScore() / maxFused : 0;
            double score = RRF_WEIGHT * normalisedFused + COVERAGE_WEIGHT * coverage;
            scored.add(new Scored(candidate.clauseId(), Math.min(1.0, Math.max(0.0, score))));
        }
        scored.sort((left, right) -> Double.compare(right.score(), left.score()));
        return scored;
    }
}
