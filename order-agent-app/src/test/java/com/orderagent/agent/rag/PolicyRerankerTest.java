package com.orderagent.agent.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyRerankerTest {

    @Test
    void boostsCandidatesCoveringMoreQueryTermsEspeciallyInTitle() {
        PolicyReranker reranker = new PolicyReranker();
        List<PolicyReranker.Candidate> candidates = List.of(
                new PolicyReranker.Candidate("WIN-01", "退货期限（标准 / VIP / 硬上限）",
                        "普通会员自签收之日起 15 天内可申请无理由退货。", 0.5),
                new PolicyReranker.Candidate("OPEN-01", "拆封退货规则",
                        "化妆品（COSMETICS）拆封后不可退，质量问题除外。", 0.5));

        List<PolicyReranker.Scored> ranked = reranker.rerank("拆封的化妆品还能退吗", candidates);

        assertThat(ranked).extracting(PolicyReranker.Scored::clauseId).containsExactly("OPEN-01", "WIN-01");
        assertThat(ranked.get(0).score()).isGreaterThan(ranked.get(1).score());
        assertThat(ranked.get(0).score()).isBetween(0.0, 1.0);
    }

    @Test
    void preservesFusedScoreWhenCoverageIsEqual() {
        PolicyReranker reranker = new PolicyReranker();
        List<PolicyReranker.Scored> ranked = reranker.rerank("退货", List.of(
                new PolicyReranker.Candidate("A", "退货", "可退", 0.8),
                new PolicyReranker.Candidate("B", "退货", "可退", 0.6)));

        assertThat(ranked).extracting(PolicyReranker.Scored::clauseId).containsExactly("A", "B");
        assertThat(ranked.get(0).score()).isGreaterThan(ranked.get(1).score());
    }

    @Test
    void weightsTitleMatchesDoubleContentMatches() {
        PolicyReranker reranker = new PolicyReranker();
        List<PolicyReranker.Candidate> candidates = List.of(
                new PolicyReranker.Candidate("CONTENT-ONLY", "普通退货说明", "商品拆封后按规则处理。", 0.5),
                new PolicyReranker.Candidate("TITLE-ONLY", "拆封退货说明", "商品签收后按规则处理。", 0.5));

        List<PolicyReranker.Scored> ranked = reranker.rerank("拆封", candidates);

        assertThat(ranked).extracting(PolicyReranker.Scored::clauseId)
                .containsExactly("TITLE-ONLY", "CONTENT-ONLY");
        assertThat(ranked.get(0).score()).isGreaterThan(ranked.get(1).score());
        assertThat(ranked.get(0).score()).isBetween(0.0, 1.0);
        assertThat(ranked.get(1).score()).isBetween(0.0, 1.0);
    }
}
