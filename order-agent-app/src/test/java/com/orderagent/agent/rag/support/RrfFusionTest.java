package com.orderagent.agent.rag.support;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class RrfFusionTest {

    @Test
    void fusesRankingsWithK60AndDeterministicTieOrder() {
        List<String> vector = List.of("a", "b", "c");
        List<String> keyword = List.of("b", "d", "e");

        Map<String, Double> scores = RrfFusion.scores(vector, keyword, 60);
        assertThat(scores.get("b")).isCloseTo(1.0 / 61 + 1.0 / 62, within(1e-12));
        assertThat(scores.get("a")).isCloseTo(1.0 / 61, within(1e-12));
        assertThat(scores.get("d")).isCloseTo(1.0 / 62, within(1e-12));
        assertThat(scores.get("c")).isCloseTo(1.0 / 63, within(1e-12));
        assertThat(scores.get("e")).isCloseTo(1.0 / 63, within(1e-12));

        List<String> order = RrfFusion.fuse(vector, keyword, 60);
        assertThat(order).containsExactly("b", "a", "d", "c", "e");
    }

    @Test
    void defaultKIs60() {
        assertThat(RrfFusion.DEFAULT_K).isEqualTo(60);
    }
}
