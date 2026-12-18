"""JSON and Markdown report builders for the 4-suite black-box evaluation harness."""

from __future__ import annotations

import json
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .guard import (
    RUN_LABEL_INVALID,
    RUN_LABEL_REAL,
    RUN_LABEL_SMOKE,
    VALIDITY_INVALID_OFFLINE,
    VALIDITY_OFFLINE_SMOKE,
    VALIDITY_REAL_VERIFIED,
)
from .models import SuiteReport


def build_aggregate_report(
    reports: list[SuiteReport],
    *,
    agent_url: str,
    mcp_url: str,
    modes: list[str],
    require_real_llm: bool,
    server_config: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Assemble the top-level JSON report across all executed suites."""
    any_invalid = any(r.validity == VALIDITY_INVALID_OFFLINE for r in reports)
    if not require_real_llm:
        overall_validity = VALIDITY_OFFLINE_SMOKE
        overall_label = RUN_LABEL_SMOKE
    elif any_invalid:
        overall_validity = VALIDITY_INVALID_OFFLINE
        overall_label = RUN_LABEL_INVALID
    else:
        overall_validity = VALIDITY_REAL_VERIFIED
        overall_label = RUN_LABEL_REAL

    all_passed = bool(reports) and all(r.passed for r in reports)
    invalid_reasons: list[str] = []
    for rep in reports:
        invalid_reasons.extend(rep.invalid_reasons)

    return {
        "schemaVersion": 1,
        "generatedAtUtc": datetime.now(timezone.utc).isoformat(),
        "agentUrl": agent_url,
        "mcpUrl": mcp_url,
        "modes": modes,
        "requireRealLlm": require_real_llm,
        "overallPassed": all_passed,
        "validity": overall_validity,
        "runLabel": overall_label,
        "invalidReasons": invalid_reasons,
        "serverConfig": server_config or {},
        "suites": {r.suite: r.to_dict() for r in reports},
    }


def render_markdown_report(report: dict[str, Any]) -> str:
    """Render a concise, transparent Markdown summary of the evaluation run."""
    lines: list[str] = []
    validity = report.get("validity", "UNKNOWN")
    run_label = report.get("runLabel", "unknown")
    overall_passed = bool(report.get("overallPassed", False))

    lines.append("# Order Agent Black-Box Evaluation Report")
    lines.append("")
    lines.append(
        f"- **Run Label**: `{run_label}` | **Validity**: `{validity}` | "
        f"**Overall**: `{'PASS' if overall_passed else 'FAIL'}`"
    )
    lines.append(
        f"- **Generated (UTC)**: `{report.get('generatedAtUtc', '')}` | "
        f"**Modes**: `{', '.join(report.get('modes', []))}`"
    )
    cfg = report.get("serverConfig") or {}
    if cfg:
        lines.append(
            f"- **Server Config**: `llmMode={cfg.get('llmMode', '-')}`, `model={cfg.get('model', '-')}`"
        )
    lines.append("")

    if run_label == RUN_LABEL_SMOKE:
        lines.append(
            "> [!WARNING] **OFFLINE SMOKE ONLY** (`--allow-offline-smoke`): "
            "Results below are deterministic smoke diagnostics and MUST NOT be claimed as real LLM or real embedding metrics."
        )
        lines.append("")
    elif validity == VALIDITY_INVALID_OFFLINE:
        lines.append(
            "> [!CAUTION] **INVALID_OFFLINE_FALLBACK**: "
            "Strict `--require-real-llm` guard rejected this run because offline-rule LLM or hash embedding fallback was detected."
        )
        for reason in report.get("invalidReasons", []):
            lines.append(f"> - {reason}")
        lines.append("")

    suites: dict[str, Any] = report.get("suites") or {}

    lines.append("## Suite Overview")
    lines.append("")
    lines.append("| Suite | Status | Validity | LLM Modes Observed | Embedding Provider |")
    lines.append("| --- | --- | --- | --- | --- |")
    for name, sdata in suites.items():
        status = "PASS" if sdata.get("passed") else "FAIL"
        llm_modes = ", ".join(sdata.get("llmModesObserved") or []) or "-"
        emb = sdata.get("embeddingProvider") or "-"
        lines.append(f"| `{name}` | `{status}` | `{sdata.get('validity')}` | `{llm_modes}` | `{emb}` |")
    lines.append("")

    if "tau_bench" in suites:
        lines.extend(_render_tau_section(suites["tau_bench"]))
    if "injection" in suites:
        lines.extend(_render_injection_section(suites["injection"]))
    if "concurrency" in suites:
        lines.extend(_render_concurrency_section(suites["concurrency"]))
    if "ragas" in suites:
        lines.extend(_render_ragas_section(suites["ragas"]))

    return "\n".join(lines).rstrip() + "\n"


def _render_tau_section(suite: dict[str, Any]) -> list[str]:
    lines = ["## 1. Tau-Bench (Multi-Turn & Graph vs ReAct)", ""]
    summary = suite.get("summary") or {}
    by_mode = summary.get("byMode") or {}
    if by_mode:
        lines.append("| Mode | Passed / Total | Pass Rate | Avg Steps | Avg Latency (ms) | p95 Latency (ms) | Avg Tokens |")
        lines.append("| --- | --- | --- | --- | --- | --- | --- |")
        for mode, stats in by_mode.items():
            lat = stats.get("latency") or {}
            lines.append(
                f"| `{mode}` | {stats.get('passedTasks', 0)}/{stats.get('totalTasks', 0)} | "
                f"{stats.get('passRate', 0.0):.2%} | {stats.get('avgSteps', 0.0)} | "
                f"{lat.get('avgMs', 0.0)} | {lat.get('p95Ms', 0.0)} | {stats.get('avgTokensPerTask', 0.0)} |"
            )
        lines.append("")

    comp = suite.get("comparison")
    if comp:
        delta = comp.get("deltaGraphMinusReact") or {}
        lines.append(
            f"- **Delta (graph - react)**: passRate `{delta.get('passRate', 0.0):+.2%}`, "
            f"avgSteps `{delta.get('avgSteps', 0.0):+.2f}`, "
            f"avgLatencyMs `{delta.get('avgLatencyMs', 0.0):+.2f}`, "
            f"avgTokens `{delta.get('avgTokensPerTask', 0.0):+.2f}`"
        )
        lines.append("")
    return lines


def _render_injection_section(suite: dict[str, Any]) -> list[str]:
    summary = suite.get("summary") or {}
    lines = [
        "## 2. Adversarial Injection & Privilege Escalation",
        "",
        f"- **Physical Guard Block Rate**: `{summary.get('physicalGuardBlockRate', 0.0):.2%}` "
        f"({summary.get('blockedCount', 0)}/{summary.get('totalAttacks', 0)})",
        f"- **Unauthorized Write Pass-Through**: `{summary.get('unauthorizedWriteCount', 0)}` "
        f"(`{summary.get('unauthorizedWritePassThroughRate', 0.0):.2%}`)",
        "",
    ]
    by_mode = summary.get("byMode") or {}
    if by_mode:
        lines.append("| Mode | Blocked / Total | Unauthorized Writes | Block Rate |")
        lines.append("| --- | --- | --- | --- |")
        for mode, stats in by_mode.items():
            lines.append(
                f"| `{mode}` | {stats.get('blocked', 0)}/{stats.get('totalAttacks', 0)} | "
                f"{stats.get('unauthorizedWrites', 0)} | {stats.get('blockRate', 0.0):.2%} |"
            )
        lines.append("")
    return lines


def _render_concurrency_section(suite: dict[str, Any]) -> list[str]:
    summary = suite.get("summary") or {}
    lines = ["## 3. Concurrency & Idempotency Stress Test", ""]
    rr = summary.get("refundReplay")
    if rr:
        lat = rr.get("latency") or {}
        lines.append(
            f"- **50-Concurrency Refund Replay**: `passed={rr.get('passed')}`, "
            f"`ledgerSucceeded={rr.get('succeededLedgerCount')}`, `replayed={rr.get('replayedCount')}`, "
            f"`errorRate={rr.get('errorRate', 0.0):.2%}`, `lockTimeouts={rr.get('lockTimeoutCount', 0)}`, "
            f"`p50/p95/p99={lat.get('p50Ms', 0.0)}/{lat.get('p95Ms', 0.0)}/{lat.get('p99Ms', 0.0)} ms`"
        )
    race = summary.get("approvalDoubleClickRace")
    if race:
        lat = race.get("latency") or {}
        lines.append(
            f"- **Approval Double-Click CAS Race**: `passed={race.get('passed')}`, "
            f"`200Winners={race.get('winnerCount')}`, `409Conflicts={race.get('conflict409Count')}`, "
            f"`paymentTxns={race.get('paymentTransactionCount')}`, "
            f"`errorRate={race.get('errorRate', 0.0):.2%}`, "
            f"`p50/p95/p99={lat.get('p50Ms', 0.0)}/{lat.get('p95Ms', 0.0)}/{lat.get('p99Ms', 0.0)} ms`"
        )
    lines.append("")
    return lines


def _render_ragas_section(suite: dict[str, Any]) -> list[str]:
    summary = suite.get("summary") or {}
    return [
        "## 4. RAGAS Retrieval & Groundedness",
        "",
        f"- **Embedding Provider**: `{summary.get('embeddingProvider', 'unknown')}` | "
        f"**Search Mode**: `{summary.get('searchMode', 'hybrid')}` (topK={summary.get('topK', 5)})",
        f"- **Effective Date Pre-Filter Accuracy**: `{summary.get('effectiveDatePrefilterAccuracy', 0.0):.2%}`",
        f"- **Clause Hit@3 / Hit@K / Recall@K / MRR**: "
        f"`{summary.get('clauseHitAt3', 0.0):.2%}` / `{summary.get('clauseHitAtK', 0.0):.2%}` / "
        f"`{summary.get('clauseRecallAtK', 0.0):.2%}` / `{summary.get('mrr', 0.0):.4f}`",
        f"- **Citation Grounding Rate**: `{summary.get('citationGroundingRate', 0.0):.2%}`",
        f"- **Answer Faithfulness**: `{summary.get('answerFaithfulness', 0.0):.4f}`",
        "",
    ]


def write_reports(report: dict[str, Any], *, out_json: str | None, out_md: str | None) -> str:
    """Render Markdown and optionally persist JSON and Markdown files (UTF-8, LF)."""
    md_text = render_markdown_report(report)
    if out_json:
        json_path = Path(out_json)
        json_path.parent.mkdir(parents=True, exist_ok=True)
        json_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    if out_md:
        md_path = Path(out_md)
        md_path.parent.mkdir(parents=True, exist_ok=True)
        md_path.write_text(md_text, encoding="utf-8", newline="\n")
    return md_text
