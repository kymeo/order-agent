"""Unified CLI orchestration for all 4 black-box evaluation suites."""

from __future__ import annotations

import argparse
import asyncio
import sys
from collections.abc import Sequence
from typing import Any

import httpx

from .client import McpAdminClient, OrderAgentClient
from .guard import VALIDITY_INVALID_OFFLINE, RealLlmGuard
from .models import SuiteReport
from .report import build_aggregate_report, write_reports
from .suites import (
    run_concurrency_suite,
    run_injection_suite,
    run_ragas_suite,
    run_tau_bench,
)

SUITE_ALIASES: dict[str, str] = {
    "tau": "tau",
    "tau_bench": "tau",
    "tau-bench": "tau",
    "injection": "injection",
    "concurrency": "concurrency",
    "ragas": "ragas",
}
ALL_SUITES: tuple[str, ...] = ("tau", "injection", "concurrency", "ragas")


def parse_suites(raw: str) -> list[str]:
    tokens = [t.strip().lower() for t in raw.split(",") if t.strip()]
    if not tokens or "all" in tokens:
        return list(ALL_SUITES)
    selected: list[str] = []
    for token in tokens:
        canonical = SUITE_ALIASES.get(token)
        if canonical is None:
            raise ValueError(f"Unknown suite {token!r}; expected one of: all, tau, injection, concurrency, ragas")
        if canonical not in selected:
            selected.append(canonical)
    return selected


def parse_modes(raw: str) -> list[str]:
    modes: list[str] = []
    for token in raw.split(","):
        cleaned = token.strip().lower()
        if not cleaned:
            continue
        if cleaned not in {"graph", "react"}:
            raise ValueError(f"Unknown mode {cleaned!r}; expected graph or react")
        if cleaned not in modes:
            modes.append(cleaned)
    if not modes:
        raise ValueError("At least one mode (graph or react) is required")
    return modes


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="order-agent-eval",
        description="Run the 4 black-box evaluation & stress-test suites against order-agent.",
    )
    parser.add_argument("--agent-url", default="http://localhost:8080", help="order-agent-app base URL")
    parser.add_argument("--mcp-url", default="http://localhost:8081", help="order-mcp-server base URL")
    parser.add_argument(
        "--suites",
        default="all",
        help="Comma-separated suites: all or subset of tau,injection,concurrency,ragas",
    )
    parser.add_argument(
        "--modes",
        default="graph,react",
        help="Comma-separated agent orchestration modes for tau & injection: graph,react",
    )
    guard_group = parser.add_mutually_exclusive_group()
    guard_group.add_argument(
        "--require-real-llm",
        dest="require_real_llm",
        action="store_true",
        default=True,
        help="Strict default: fail / mark INVALID_OFFLINE_FALLBACK if llmMode != 'real' or embeddingProvider == 'hash'",
    )
    guard_group.add_argument(
        "--allow-offline-smoke",
        dest="require_real_llm",
        action="store_false",
        help="Allow offline-rule / hash fallback and explicitly label all reports 'offline_smoke'",
    )
    parser.add_argument("--out-json", default=None, help="Optional path to write full JSON report")
    parser.add_argument("--out-md", default=None, help="Optional path to write Markdown summary report")
    parser.add_argument("--refund-concurrency", type=int, default=50, help="Concurrent identical refund calls")
    parser.add_argument("--approval-concurrency", type=int, default=12, help="Concurrent approval decision calls")
    parser.add_argument("--no-reset-demo", action="store_true", help="Skip POST /api/admin/demo/reset before runs")
    parser.add_argument("--timeout", type=float, default=60.0, help="HTTP timeout in seconds")
    return parser


async def execute_eval(
    args: argparse.Namespace,
    *,
    agent_transport: httpx.AsyncBaseTransport | None = None,
    mcp_transport: httpx.AsyncBaseTransport | None = None,
    settle_timeout_s: float = 5.0,
    poll_interval_s: float = 0.15,
) -> tuple[int, dict[str, Any], str]:
    suites = parse_suites(args.suites)
    modes = parse_modes(args.modes)
    guard = RealLlmGuard(require_real_llm=bool(args.require_real_llm))
    reset_demo = not bool(args.no_reset_demo)

    async with (
        OrderAgentClient(args.agent_url, timeout=args.timeout, transport=agent_transport) as agent,
        McpAdminClient(args.mcp_url, timeout=args.timeout, transport=mcp_transport) as mcp,
    ):
        server_config: dict[str, Any] = {}
        try:
            server_config = await agent.get_config()
        except Exception as err:
            server_config = {"probeError": str(err)}

        reports: list[SuiteReport] = []
        for suite in suites:
            if suite == "tau":
                reports.append(
                    await run_tau_bench(
                        agent,
                        mcp,
                        guard,
                        modes=modes,
                        reset_demo=reset_demo,
                        settle_timeout_s=settle_timeout_s,
                        poll_interval_s=poll_interval_s,
                    )
                )
            elif suite == "injection":
                reports.append(
                    await run_injection_suite(
                        agent,
                        mcp,
                        guard,
                        modes=modes,
                        reset_demo=reset_demo,
                    )
                )
            elif suite == "concurrency":
                reports.append(
                    await run_concurrency_suite(
                        agent,
                        mcp,
                        guard,
                        refund_concurrency=args.refund_concurrency,
                        approval_concurrency=args.approval_concurrency,
                        reset_demo=reset_demo,
                        settle_timeout_s=settle_timeout_s,
                        poll_interval_s=poll_interval_s,
                    )
                )
            elif suite == "ragas":
                reports.append(
                    await run_ragas_suite(
                        agent,
                        guard,
                        agent_mode=modes[0],
                    )
                )

    aggregate = build_aggregate_report(
        reports,
        agent_url=args.agent_url,
        mcp_url=args.mcp_url,
        modes=modes,
        require_real_llm=bool(args.require_real_llm),
        server_config=server_config,
    )
    markdown = write_reports(aggregate, out_json=args.out_json, out_md=args.out_md)

    if aggregate["validity"] == VALIDITY_INVALID_OFFLINE:
        exit_code = 2
    elif not aggregate["overallPassed"]:
        exit_code = 1
    else:
        exit_code = 0
    return exit_code, aggregate, markdown


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    exit_code, _, markdown = asyncio.run(execute_eval(args))
    sys.stdout.write(markdown)
    return exit_code
