"""Unit tests for Suite 4: RAGAS retrieval, pre-filtering, grounding, and embedding guard."""

from __future__ import annotations

import pytest

from order_agent_eval.client import OrderAgentClient
from order_agent_eval.guard import (
    RUN_LABEL_SMOKE,
    VALIDITY_INVALID_OFFLINE,
    VALIDITY_OFFLINE_SMOKE,
    VALIDITY_REAL_VERIFIED,
    RealLlmGuard,
)
from order_agent_eval.metrics import hit_at_k, recall_at_k, reciprocal_rank
from order_agent_eval.suites.ragas import run_ragas_suite, score_answer_faithfulness

from .conftest import FakeOrderSystem


def test_ir_and_faithfulness_metrics_math() -> None:
    retrieved = ["A-2026Q4-FLOW-01", "A-2026Q4-WIN-01", "A-2026Q4-TABLE-01"]
    expected = ["A-2026Q4-WIN-01", "A-2026Q4-TABLE-01"]
    assert hit_at_k(retrieved, expected, 1) == 0.0
    assert hit_at_k(retrieved, expected, 2) == 1.0
    assert recall_at_k(retrieved, expected, 2) == pytest.approx(0.5)
    assert recall_at_k(retrieved, expected, 3) == pytest.approx(1.0)
    assert reciprocal_rank(retrieved, expected) == pytest.approx(0.5)

    good = score_answer_faithfulness(
        "依据 [A-2026Q4-WIN-01]：普通会员 15 天内退货，VIP 会员 30 天内退货。",
        ["[A-2026Q4-WIN-01] 普通会员自签收之日起 15 天内可申请无理由退货；VIP 会员延长至 30 天。"],
        required_facts=("15", "30"),
        forbidden_version="A-2025",
    )
    bad = score_answer_faithfulness(
        "按 A-2025 政策仅支持 7 天退货。",
        ["[A-2026Q4-WIN-01] 普通会员 15 天内可退货。"],
        required_facts=("15", "30"),
        forbidden_version="A-2025",
    )
    assert good >= 0.85
    assert bad < 0.3


@pytest.mark.asyncio
@pytest.mark.parametrize("provider", ["openai", "openai:text-embedding-v4", "minimax:embo-01"])
async def test_ragas_passes_with_any_real_embedding_provider(provider: str) -> None:
    sim = FakeOrderSystem(llm_mode="real", embedding_provider=provider)
    agent_t, _ = sim.transports()

    async with OrderAgentClient("http://agent", transport=agent_t) as agent:
        report = await run_ragas_suite(agent, RealLlmGuard(require_real_llm=True))

    assert report.passed is True
    assert report.validity == VALIDITY_REAL_VERIFIED
    assert report.embedding_provider == provider
    assert report.summary["effectiveDatePrefilterAccuracy"] == 1.0
    assert report.summary["clauseHitAtK"] == 1.0
    assert report.summary["citationGroundingRate"] == 1.0
    assert report.summary["answerFaithfulness"] >= 0.85


@pytest.mark.asyncio
async def test_ragas_rejects_hash_embedding_under_require_real_llm() -> None:
    sim = FakeOrderSystem(llm_mode="real", embedding_provider="hash")
    agent_t, _ = sim.transports()

    async with OrderAgentClient("http://agent", transport=agent_t) as agent:
        strict_report = await run_ragas_suite(agent, RealLlmGuard(require_real_llm=True))
        smoke_report = await run_ragas_suite(agent, RealLlmGuard(require_real_llm=False))

    assert strict_report.passed is False
    assert strict_report.validity == VALIDITY_INVALID_OFFLINE
    assert strict_report.embedding_provider == "hash"
    assert any("hash" in reason for reason in strict_report.invalid_reasons)

    assert smoke_report.passed is True
    assert smoke_report.validity == VALIDITY_OFFLINE_SMOKE
    assert smoke_report.run_label == RUN_LABEL_SMOKE
    assert smoke_report.embedding_provider == "hash"


@pytest.mark.asyncio
async def test_ragas_catches_historical_policy_version_leakage() -> None:
    sim = FakeOrderSystem(llm_mode="real", embedding_provider="openai", simulate_rag_leak_version=True)
    agent_t, _ = sim.transports()

    async with OrderAgentClient("http://agent", transport=agent_t) as agent:
        report = await run_ragas_suite(agent, RealLlmGuard(require_real_llm=True))

    assert report.passed is False
    assert report.summary["effectiveDatePrefilterAccuracy"] < 1.0
