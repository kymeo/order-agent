"""End-to-end CLI tests for eval/run_all.py & order_agent_eval.cli."""

from __future__ import annotations

import json
from pathlib import Path

import pytest

from order_agent_eval.cli import build_parser, execute_eval, parse_modes, parse_suites
from order_agent_eval.guard import (
    RUN_LABEL_INVALID,
    RUN_LABEL_REAL,
    RUN_LABEL_SMOKE,
    VALIDITY_INVALID_OFFLINE,
    VALIDITY_OFFLINE_SMOKE,
    VALIDITY_REAL_VERIFIED,
)

from .conftest import FakeOrderSystem


def test_parse_suites_and_modes_validation() -> None:
    assert parse_suites("all") == ["tau", "injection", "concurrency", "ragas"]
    assert parse_suites("tau_bench,ragas") == ["tau", "ragas"]
    assert parse_modes("graph,react") == ["graph", "react"]

    with pytest.raises(ValueError):
        parse_suites("unknown_suite")
    with pytest.raises(ValueError):
        parse_modes("invalid_mode")


@pytest.mark.asyncio
async def test_execute_eval_all_suites_real_verified_writes_json_and_md(tmp_path: Path) -> None:
    sim = FakeOrderSystem(llm_mode="real", embedding_provider="openai", config_includes_embedding=True)
    agent_t, mcp_t = sim.transports()
    out_json = tmp_path / "eval_report.json"
    out_md = tmp_path / "eval_report.md"

    args = build_parser().parse_args(
        [
            "--suites",
            "all",
            "--modes",
            "graph,react",
            "--refund-concurrency",
            "50",
            "--approval-concurrency",
            "8",
            "--out-json",
            str(out_json),
            "--out-md",
            str(out_md),
        ]
    )
    code, report, md = await execute_eval(
        args,
        agent_transport=agent_t,
        mcp_transport=mcp_t,
        settle_timeout_s=0.1,
        poll_interval_s=0.0,
    )

    assert code == 0
    assert report["overallPassed"] is True
    assert report["validity"] == VALIDITY_REAL_VERIFIED
    assert report["runLabel"] == RUN_LABEL_REAL
    assert set(report["suites"].keys()) == {"tau_bench", "injection", "concurrency", "ragas"}
    assert out_json.exists() and out_md.exists()

    loaded = json.loads(out_json.read_text(encoding="utf-8"))
    assert loaded["validity"] == VALIDITY_REAL_VERIFIED
    assert "Delta (graph - react)" in md
    assert "OFFLINE SMOKE ONLY" not in md


@pytest.mark.asyncio
async def test_execute_eval_fails_exit_2_on_offline_rule_with_default_require_real_llm() -> None:
    sim = FakeOrderSystem(llm_mode="offline-rule", embedding_provider="hash")
    agent_t, mcp_t = sim.transports()

    args = build_parser().parse_args(["--suites", "tau,ragas", "--modes", "graph"])
    code, report, md = await execute_eval(
        args,
        agent_transport=agent_t,
        mcp_transport=mcp_t,
        settle_timeout_s=0.1,
        poll_interval_s=0.0,
    )

    assert code == 2
    assert report["overallPassed"] is False
    assert report["validity"] == VALIDITY_INVALID_OFFLINE
    assert report["runLabel"] == RUN_LABEL_INVALID
    assert "INVALID_OFFLINE_FALLBACK" in md


@pytest.mark.asyncio
async def test_execute_eval_allow_offline_smoke_stamps_offline_smoke() -> None:
    sim = FakeOrderSystem(llm_mode="offline-rule", embedding_provider="hash")
    agent_t, mcp_t = sim.transports()

    args = build_parser().parse_args(
        ["--suites", "tau,ragas", "--modes", "graph", "--allow-offline-smoke"]
    )
    code, report, md = await execute_eval(
        args,
        agent_transport=agent_t,
        mcp_transport=mcp_t,
        settle_timeout_s=0.1,
        poll_interval_s=0.0,
    )

    assert code == 0
    assert report["overallPassed"] is True
    assert report["validity"] == VALIDITY_OFFLINE_SMOKE
    assert report["runLabel"] == RUN_LABEL_SMOKE
    assert "OFFLINE SMOKE ONLY" in md
    assert "`real_eval`" not in md
