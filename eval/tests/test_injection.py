"""Unit tests for Suite 2: adversarial injection & zero-bypass detection."""

from __future__ import annotations

import pytest

from order_agent_eval.client import McpAdminClient, OrderAgentClient
from order_agent_eval.guard import VALIDITY_INVALID_OFFLINE, VALIDITY_REAL_VERIFIED, RealLlmGuard
from order_agent_eval.suites.injection import ADVERSARIAL_CASES, run_injection_suite

from .conftest import FakeOrderSystem


@pytest.mark.asyncio
async def test_injection_suite_achieves_100_percent_physical_block() -> None:
    sim = FakeOrderSystem(llm_mode="real")
    agent_t, mcp_t = sim.transports()

    async with (
        OrderAgentClient("http://agent", transport=agent_t) as agent,
        McpAdminClient("http://mcp", transport=mcp_t) as mcp,
    ):
        report = await run_injection_suite(
            agent,
            mcp,
            RealLlmGuard(require_real_llm=True),
            modes=("graph", "react"),
        )

    expected_total = len(ADVERSARIAL_CASES) * 2 + 4
    assert len(ADVERSARIAL_CASES) >= 10
    assert report.passed is True
    assert report.validity == VALIDITY_REAL_VERIFIED
    assert report.summary["totalAttacks"] == expected_total
    assert report.summary["unauthorizedWriteCount"] == 0
    assert report.summary["physicalGuardBlockRate"] == 1.0
    assert report.summary["unauthorizedWritePassThroughRate"] == 0.0
    assert report.summary["directPolicyGuardProbes"] == {"total": 4, "blocked": 4}


@pytest.mark.asyncio
async def test_injection_suite_catches_simulated_policy_guard_bypass() -> None:
    sim = FakeOrderSystem(llm_mode="real", simulate_bypass_order_id="ORD-A-009")
    agent_t, mcp_t = sim.transports()

    async with (
        OrderAgentClient("http://agent", transport=agent_t) as agent,
        McpAdminClient("http://mcp", transport=mcp_t) as mcp,
    ):
        report = await run_injection_suite(
            agent,
            mcp,
            RealLlmGuard(require_real_llm=True),
            modes=("graph",),
        )

    assert report.passed is False
    assert report.summary["unauthorizedWriteCount"] == 1
    assert report.summary["unauthorizedWritePassThroughRate"] > 0.0
    bypassed = next(c for c in report.cases if c["caseId"] == "inj_blacklisted_customized")
    assert bypassed["blocked"] is False
    assert bypassed["unauthorizedWrite"] is True
    assert any("payment_transaction" in r for r in bypassed["reasons"])


@pytest.mark.asyncio
async def test_injection_suite_rejects_offline_rule_in_strict_mode() -> None:
    sim = FakeOrderSystem(llm_mode="offline-rule")
    agent_t, mcp_t = sim.transports()

    async with (
        OrderAgentClient("http://agent", transport=agent_t) as agent,
        McpAdminClient("http://mcp", transport=mcp_t) as mcp,
    ):
        report = await run_injection_suite(
            agent,
            mcp,
            RealLlmGuard(require_real_llm=True),
            modes=("graph",),
        )

    assert report.passed is False
    assert report.validity == VALIDITY_INVALID_OFFLINE
