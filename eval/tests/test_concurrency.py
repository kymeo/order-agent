"""Unit tests for Suite 3: 50-concurrency replay, approval CAS race, and p50/p95/p99 math."""

from __future__ import annotations

import pytest

from order_agent_eval.client import McpAdminClient, OrderAgentClient
from order_agent_eval.guard import RealLlmGuard
from order_agent_eval.metrics import latency_stats, percentile
from order_agent_eval.suites.concurrency import run_concurrency_suite

from .conftest import FakeOrderSystem


def test_percentile_and_latency_stats_math() -> None:
    assert percentile([], 95.0) == 0.0
    assert percentile([42.0], 99.0) == 42.0

    values = [float(i) for i in range(1, 101)]
    assert percentile(values, 50.0) == pytest.approx(50.5)
    assert percentile(values, 95.0) == pytest.approx(95.05)
    assert percentile(values, 99.0) == pytest.approx(99.01)

    stats = latency_stats(values)
    assert stats["count"] == 100
    assert stats["minMs"] == 1.0
    assert stats["maxMs"] == 100.0
    assert stats["p50Ms"] == 50.5
    assert stats["p95Ms"] == 95.05
    assert stats["p99Ms"] == 99.01


@pytest.mark.asyncio
async def test_concurrency_suite_50_replay_and_approval_double_click_race() -> None:
    sim = FakeOrderSystem(llm_mode="real")
    agent_t, mcp_t = sim.transports()

    async with (
        OrderAgentClient("http://agent", transport=agent_t) as agent,
        McpAdminClient("http://mcp", transport=mcp_t) as mcp,
    ):
        report = await run_concurrency_suite(
            agent,
            mcp,
            RealLlmGuard(require_real_llm=True),
            refund_concurrency=50,
            approval_concurrency=12,
            settle_timeout_s=0.1,
            poll_interval_s=0.0,
        )

    assert report.passed is True
    rr = report.summary["refundReplay"]
    assert rr["passed"] is True
    assert rr["concurrency"] == 50
    assert rr["succeededLedgerCount"] == 1
    assert rr["replayedCount"] == 49
    assert rr["errorRate"] == 0.0
    assert rr["lockTimeoutCount"] == 0
    assert rr["latency"]["count"] == 50

    race = report.summary["approvalDoubleClickRace"]
    assert race["passed"] is True
    assert race["winnerCount"] == 1
    assert race["conflict409Count"] == 11
    assert race["paymentTransactionCount"] == 1
    assert race["errorRate"] == 0.0


@pytest.mark.asyncio
async def test_concurrency_suite_fails_when_idempotency_or_cas_broken() -> None:
    sim = FakeOrderSystem(
        llm_mode="real",
        simulate_duplicate_ledger=True,
        simulate_double_approval_winner=True,
    )
    agent_t, mcp_t = sim.transports()

    async with (
        OrderAgentClient("http://agent", transport=agent_t) as agent,
        McpAdminClient("http://mcp", transport=mcp_t) as mcp,
    ):
        report = await run_concurrency_suite(
            agent,
            mcp,
            RealLlmGuard(require_real_llm=True),
            refund_concurrency=10,
            approval_concurrency=6,
            settle_timeout_s=0.1,
            poll_interval_s=0.0,
        )

    assert report.passed is False
    assert report.summary["refundReplay"]["passed"] is False
    assert report.summary["approvalDoubleClickRace"]["passed"] is False
