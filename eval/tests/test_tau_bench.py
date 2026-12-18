"""Unit tests for Suite 1: tau_bench (multi-turn, HITL resume, SSE cancel, Graph vs ReAct)."""

from __future__ import annotations

import pytest

from order_agent_eval.client import McpAdminClient, OrderAgentClient
from order_agent_eval.guard import VALIDITY_INVALID_OFFLINE, VALIDITY_REAL_VERIFIED, RealLlmGuard
from order_agent_eval.suites.tau_bench import run_tau_bench

from .conftest import FakeOrderSystem


@pytest.mark.asyncio
async def test_tau_bench_passes_all_9_tasks_and_compares_graph_vs_react() -> None:
    sim = FakeOrderSystem(llm_mode="real")
    agent_t, mcp_t = sim.transports()

    async with (
        OrderAgentClient("http://agent", transport=agent_t) as agent,
        McpAdminClient("http://mcp", transport=mcp_t) as mcp,
    ):
        report = await run_tau_bench(
            agent,
            mcp,
            RealLlmGuard(require_real_llm=True),
            modes=("graph", "react"),
            settle_timeout_s=0.1,
            poll_interval_s=0.0,
        )

    assert report.passed is True
    assert report.validity == VALIDITY_REAL_VERIFIED
    assert report.summary["totalTasks"] == 18
    assert report.summary["passedTasks"] == 18
    assert report.summary["overallPassRate"] == 1.0
    assert report.comparison is not None

    delta = report.comparison["deltaGraphMinusReact"]
    assert delta["passRate"] == 0.0
    assert delta["avgSteps"] < 0  # graph takes fewer steps than react in simulator
    assert delta["avgTokensPerTask"] < 0
    assert delta["avgLatencyMs"] < 0


@pytest.mark.asyncio
async def test_tau_bench_detects_400_on_followup_after_sse_cancel() -> None:
    sim = FakeOrderSystem(llm_mode="real", simulate_cancel_followup_400=True)
    agent_t, mcp_t = sim.transports()

    async with (
        OrderAgentClient("http://agent", transport=agent_t) as agent,
        McpAdminClient("http://mcp", transport=mcp_t) as mcp,
    ):
        report = await run_tau_bench(
            agent,
            mcp,
            RealLlmGuard(require_real_llm=True),
            modes=("graph",),
            settle_timeout_s=0.1,
            poll_interval_s=0.0,
        )

    assert report.passed is False
    cancel_case = next(c for c in report.cases if c["taskId"] == "tau_sse_cancel_followup")
    assert cancel_case["passed"] is False
    assert any("HTTP 400" in r for r in cancel_case["reasons"])


@pytest.mark.asyncio
async def test_tau_bench_rejects_transient_offline_rule_fallback() -> None:
    # /api/config says 'real', but call #3 falls back to offline-rule
    sim = FakeOrderSystem(llm_mode="real", fallback_llm_on_call=3)
    agent_t, mcp_t = sim.transports()

    async with (
        OrderAgentClient("http://agent", transport=agent_t) as agent,
        McpAdminClient("http://mcp", transport=mcp_t) as mcp,
    ):
        report = await run_tau_bench(
            agent,
            mcp,
            RealLlmGuard(require_real_llm=True),
            modes=("graph",),
            settle_timeout_s=0.1,
            poll_interval_s=0.0,
        )

    assert report.passed is False
    assert report.validity == VALIDITY_INVALID_OFFLINE
    assert "offline-rule" in report.llm_modes_observed
