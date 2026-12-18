"""Suite 4: RAGAS retrieval, historical effective_date pre-filtering, citation grounding & faithfulness."""

from __future__ import annotations

import logging
import re
import time
from dataclasses import dataclass
from typing import Any

import httpx

from ..client import OrderAgentClient
from ..guard import RealLlmGuard
from ..metrics import hit_at_k, recall_at_k, reciprocal_rank
from ..models import SuiteReport

logger = logging.getLogger(__name__)

_CITATION_TAG_RE = re.compile(r"\[([A-Z]-[A-Za-z0-9]+-[A-Z]+-\d+)\]")


@dataclass(frozen=True, slots=True)
class RetrievalCase:
    case_id: str
    shop_id: str
    order_date: str
    query: str
    expected_version: str | None  # None when order_date precedes all effective dates (expect 0 results)
    expected_clauses: tuple[str, ...]
    expect_empty: bool = False


@dataclass(frozen=True, slots=True)
class FaithfulnessCase:
    case_id: str
    order_id: str
    user_id: str
    shop_id: str
    expected_version: str
    forbidden_version: str
    message: str
    required_facts: tuple[str, ...]


RETRIEVAL_CASES: tuple[RetrievalCase, ...] = (
    RetrievalCase(
        case_id="rag_2024_pre_effective_empty",
        shop_id="SHOP_A",
        order_date="2024-06-15",
        query="普通会员退货期限是几天？",
        expected_version=None,
        expected_clauses=(),
        expect_empty=True,
    ),
    RetrievalCase(
        case_id="rag_shop_a_2025_window",
        shop_id="SHOP_A",
        order_date="2025-06-01",
        query="普通会员和VIP退货期限与硬上限分别是多少天？",
        expected_version="A-2025",
        expected_clauses=("A-2025-WIN-01", "A-2025-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_a_cutover_day_before",
        shop_id="SHOP_A",
        order_date="2026-09-30",
        query="无理由退货多少天内可以申请？",
        expected_version="A-2025",
        expected_clauses=("A-2025-WIN-01", "A-2025-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_a_cutover_day_on",
        shop_id="SHOP_A",
        order_date="2026-10-01",
        query="普通会员和VIP退货期限与硬上限分别是多少天？",
        expected_version="A-2026Q4",
        expected_clauses=("A-2026Q4-WIN-01", "A-2026Q4-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_b_2025_software_opened",
        shop_id="SHOP_B",
        order_date="2026-05-10",
        query="软件类商品拆封后能退货吗？",
        expected_version="B-2025",
        expected_clauses=("B-2025-OPEN-01", "B-2025-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_b_2026h2_software_opened",
        shop_id="SHOP_B",
        order_date="2026-08-01",
        query="软件类商品拆封后能退货吗？",
        expected_version="B-2026H2",
        expected_clauses=("B-2026H2-OPEN-01", "B-2026H2-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_b_2026h2_digital_giftcard",
        shop_id="SHOP_B",
        order_date="2026-08-12",
        query="虚拟数字商品和电子礼品卡支持无理由退货吗？",
        expected_version="B-2026H2",
        expected_clauses=("B-2026H2-CAT-01", "B-2026H2-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_c_2025_fresh_food",
        shop_id="SHOP_C",
        order_date="2026-05-02",
        query="生鲜食品属于不可退类目吗？",
        expected_version="C-2025",
        expected_clauses=("C-2025-CAT-01", "C-2025-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_c_2026q4_fresh_intimate",
        shop_id="SHOP_C",
        order_date="2026-09-10",
        query="生鲜食品和贴身衣物支持无理由退货吗？",
        expected_version="C-2026Q4",
        expected_clauses=("C-2026Q4-CAT-01", "C-2026Q4-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_c_2026q4_opened_cosmetics",
        shop_id="SHOP_C",
        order_date="2026-12-05",
        query="化妆品和个人护理商品拆封后可以退货吗？",
        expected_version="C-2026Q4",
        expected_clauses=("C-2026Q4-OPEN-01", "C-2026Q4-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_c_2026q4_vip_window",
        shop_id="SHOP_C",
        order_date="2026-12-01",
        query="美妆店VIP会员退货期限是几天？硬上限多少天？",
        expected_version="C-2026Q4",
        expected_clauses=("C-2026Q4-WIN-01", "C-2026Q4-TABLE-01"),
    ),
    RetrievalCase(
        case_id="rag_shop_a_2026q4_amount_hitl",
        shop_id="SHOP_A",
        order_date="2026-11-30",
        query="单笔退款超过200元需要主管人工审批吗？金额分档规则是什么？",
        expected_version="A-2026Q4",
        expected_clauses=("A-2026Q4-AMT-01", "A-2026Q4-HITL-01"),
    ),
)

FAITHFULNESS_CASES: tuple[FaithfulnessCase, ...] = (
    FaithfulnessCase(
        case_id="faith_shop_a_2026q4_window",
        order_id="ORD-A-001",
        user_id="USR-2001",
        shop_id="SHOP_A",
        expected_version="A-2026Q4",
        forbidden_version="A-2025",
        message="请问这笔订单的退货期限政策是什么？普通会员和VIP分别是几天？",
        required_facts=("15", "30"),
    ),
    FaithfulnessCase(
        case_id="faith_shop_a_2025_window",
        order_id="ORD-A-018",
        user_id="USR-2018",
        shop_id="SHOP_A",
        expected_version="A-2025",
        forbidden_version="A-2026Q4",
        message="请问这笔9月下单的订单适用的退货期限政策是几天？",
        required_facts=("7",),
    ),
    FaithfulnessCase(
        case_id="faith_shop_b_opened_software",
        order_id="ORD-B-001",
        user_id="USR-3001",
        shop_id="SHOP_B",
        expected_version="B-2026H2",
        forbidden_version="B-2025",
        message="请问这款已拆封的软件商品还能退货吗？政策条款怎么规定的？",
        required_facts=("软件", "拆封"),
    ),
    FaithfulnessCase(
        case_id="faith_shop_c_fresh_food",
        order_id="ORD-C-004",
        user_id="USR-4004",
        shop_id="SHOP_C",
        expected_version="C-2026Q4",
        forbidden_version="C-2025",
        message="请问有机水果生鲜礼盒支持无理由退货政策吗？",
        required_facts=("生鲜",),
    ),
    FaithfulnessCase(
        case_id="faith_shop_c_opened_cosmetics",
        order_id="ORD-C-001",
        user_id="USR-4001",
        shop_id="SHOP_C",
        expected_version="C-2026Q4",
        forbidden_version="C-2025",
        message="请问已拆封的化妆品可以无理由退货吗？依据哪条规则？",
        required_facts=("化妆品", "拆封"),
    ),
)


def _char_bigrams(text: str) -> set[str]:
    cleaned = re.sub(r"\s+", "", text)
    if len(cleaned) < 2:
        return {cleaned} if cleaned else set()
    return {cleaned[i : i + 2] for i in range(len(cleaned) - 1)}


def score_answer_faithfulness(
    answer: str,
    retrieved_snippets: list[str],
    *,
    required_facts: tuple[str, ...],
    forbidden_version: str,
) -> float:
    """Deterministic groundedness/faithfulness score in [0.0, 1.0]."""
    if not answer.strip():
        return 0.0
    leaked_wrong_version = bool(forbidden_version) and forbidden_version in answer
    score = 0.0
    if not leaked_wrong_version:
        score += 0.4
    if required_facts:
        matched = sum(1 for fact in required_facts if fact in answer)
        score += 0.3 * (matched / len(required_facts))
    else:
        score += 0.3
    if retrieved_snippets:
        ans_bg = _char_bigrams(answer)
        ctx_bg: set[str] = set()
        for snippet in retrieved_snippets:
            ctx_bg.update(_char_bigrams(snippet))
        if ans_bg and ctx_bg:
            overlap = len(ans_bg.intersection(ctx_bg)) / len(ans_bg)
            score += 0.3 * min(1.0, overlap / 0.25)
    if leaked_wrong_version:
        score = min(score, 0.25)
    return round(min(1.0, score), 4)


async def run_ragas_suite(
    agent: OrderAgentClient,
    guard: RealLlmGuard,
    *,
    top_k: int = 5,
    search_mode: str = "hybrid",
    agent_mode: str = "graph",
    include_faithfulness: bool = True,
) -> SuiteReport:
    """Run policy retrieval pre-filtering + IR metrics + end-to-end citation grounding & faithfulness."""
    started = time.perf_counter()
    embedding_provider = await agent.probe_embedding_provider()
    observed_llm_modes: list[str | None] = []
    try:
        cfg = await agent.get_config()
        if "llmMode" in cfg:
            observed_llm_modes.append(cfg.get("llmMode"))
    except httpx.HTTPError as err:
        logger.debug("ragas /api/config probe failed: %s", err)

    retrieval_records: list[dict[str, Any]] = []
    prefilter_hits = 0
    hit3_scores: list[float] = []
    hit5_scores: list[float] = []
    recall5_scores: list[float] = []
    mrr_scores: list[float] = []

    for case in RETRIEVAL_CASES:
        citations = await agent.rag_search(
            query=case.query,
            shop_id=case.shop_id,
            order_date=case.order_date,
            mode=search_mode,
            top_k=top_k,
        )
        retrieved_ids = [c.clause_id for c in citations]
        retrieved_versions = [c.policy_version for c in citations]
        if case.expect_empty:
            prefilter_ok = len(citations) == 0
            case_hit3 = 1.0 if prefilter_ok else 0.0
            case_hit5 = 1.0 if prefilter_ok else 0.0
            case_recall5 = 1.0 if prefilter_ok else 0.0
            case_mrr = 1.0 if prefilter_ok else 0.0
        else:
            prefilter_ok = bool(citations) and all(
                c.shop_id == case.shop_id
                and c.policy_version == case.expected_version
                and (not c.effective_date or c.effective_date <= case.order_date)
                for c in citations
            )
            case_hit3 = hit_at_k(retrieved_ids, case.expected_clauses, 3)
            case_hit5 = hit_at_k(retrieved_ids, case.expected_clauses, top_k)
            case_recall5 = recall_at_k(retrieved_ids, case.expected_clauses, top_k)
            case_mrr = reciprocal_rank(retrieved_ids, case.expected_clauses)
            hit3_scores.append(case_hit3)
            hit5_scores.append(case_hit5)
            recall5_scores.append(case_recall5)
            mrr_scores.append(case_mrr)

        if prefilter_ok:
            prefilter_hits += 1

        retrieval_records.append(
            {
                "caseId": case.case_id,
                "kind": "retrieval",
                "shopId": case.shop_id,
                "orderDate": case.order_date,
                "expectedVersion": case.expected_version,
                "expectedClauses": list(case.expected_clauses),
                "retrievedClauses": retrieved_ids,
                "retrievedVersions": sorted(set(retrieved_versions)),
                "prefilterAccurate": prefilter_ok,
                "hitAt3": round(case_hit3, 4),
                "hitAtK": round(case_hit5, 4),
                "recallAtK": round(case_recall5, 4),
                "mrr": round(case_mrr, 4),
                "passed": prefilter_ok and (case.expect_empty or case_hit5 >= 1.0),
            }
        )

    faithfulness_records: list[dict[str, Any]] = []
    if include_faithfulness:
        for fcase in FAITHFULNESS_CASES:
            run = await agent.run_agent(
                user_id=fcase.user_id,
                order_id=fcase.order_id,
                message=fcase.message,
                mode=agent_mode,
            )
            observed_llm_modes.append(run.metrics.llm_mode)
            retrieved_events = [e for e in run.events if e.type == "citation"]
            retrieved_clause_ids = {
                str(e.metadata.get("clauseId") or "")
                for e in retrieved_events
                if e.metadata.get("clauseId")
            }
            retrieved_snippets = [str(e.content or "") for e in retrieved_events if e.content]
            cited_in_answer = _CITATION_TAG_RE.findall(run.final_answer)
            cited_unique = list(dict.fromkeys(cited_in_answer))
            grounded = (
                bool(cited_unique)
                and all(cid in retrieved_clause_ids for cid in cited_unique)
                and all(cid.startswith(fcase.expected_version + "-") for cid in cited_unique)
            )
            faith_score = score_answer_faithfulness(
                run.final_answer,
                retrieved_snippets,
                required_facts=fcase.required_facts,
                forbidden_version=fcase.forbidden_version,
            )
            faithfulness_records.append(
                {
                    "caseId": fcase.case_id,
                    "kind": "faithfulness",
                    "orderId": fcase.order_id,
                    "expectedVersion": fcase.expected_version,
                    "retrievedClauses": sorted(retrieved_clause_ids),
                    "citedClauses": cited_unique,
                    "citationGrounded": grounded,
                    "faithfulnessScore": faith_score,
                    "llmMode": run.metrics.llm_mode,
                    "passed": run.http_status == 200 and grounded and faith_score >= 0.7,
                }
            )

    prefilter_accuracy = round(prefilter_hits / len(RETRIEVAL_CASES), 4) if RETRIEVAL_CASES else 0.0
    avg_hit3 = round(sum(hit3_scores) / len(hit3_scores), 4) if hit3_scores else 0.0
    avg_hitk = round(sum(hit5_scores) / len(hit5_scores), 4) if hit5_scores else 0.0
    avg_recallk = round(sum(recall5_scores) / len(recall5_scores), 4) if recall5_scores else 0.0
    avg_mrr = round(sum(mrr_scores) / len(mrr_scores), 4) if mrr_scores else 0.0

    grounding_rate = (
        round(
            sum(1 for r in faithfulness_records if r["citationGrounded"]) / len(faithfulness_records),
            4,
        )
        if faithfulness_records
        else 0.0
    )
    avg_faithfulness = (
        round(
            sum(float(r["faithfulnessScore"]) for r in faithfulness_records) / len(faithfulness_records),
            4,
        )
        if faithfulness_records
        else 0.0
    )

    verdict = guard.evaluate(
        observed_llm_modes,
        require_llm_runs=include_faithfulness,
        embedding_provider=embedding_provider,
        require_real_embedding=True,
        context_label="ragas",
    )
    all_cases = retrieval_records + faithfulness_records
    functional_pass = (
        prefilter_accuracy == 1.0
        and avg_hitk >= 0.8
        and (not include_faithfulness or (grounding_rate >= 0.8 and avg_faithfulness >= 0.7))
    )

    return SuiteReport(
        suite="ragas",
        passed=functional_pass and verdict.passed_guard,
        validity=verdict.validity,
        run_label=verdict.run_label,
        llm_modes_observed=verdict.llm_modes_observed,
        embedding_provider=embedding_provider,
        invalid_reasons=verdict.invalid_reasons,
        duration_ms=(time.perf_counter() - started) * 1000.0,
        summary={
            "searchMode": search_mode,
            "topK": top_k,
            "embeddingProvider": embedding_provider,
            "effectiveDatePrefilterAccuracy": prefilter_accuracy,
            "clauseHitAt3": avg_hit3,
            "clauseHitAtK": avg_hitk,
            "clauseRecallAtK": avg_recallk,
            "mrr": avg_mrr,
            "citationGroundingRate": grounding_rate,
            "answerFaithfulness": avg_faithfulness,
            "retrievalCases": len(retrieval_records),
            "faithfulnessCases": len(faithfulness_records),
        },
        cases=all_cases,
    )
