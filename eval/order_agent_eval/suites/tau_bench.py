"""Suite 1: Multi-turn tau-bench task suite with Graph vs ReAct side-by-side comparison."""

from __future__ import annotations

import logging
import time
from collections.abc import Sequence
from typing import Any

import httpx

from ..client import McpAdminClient, OrderAgentClient
from ..guard import RealLlmGuard
from ..metrics import latency_stats
from ..models import AgentRunResult, SuiteReport

logger = logging.getLogger(__name__)


async def _find_pending_approval_id(
    agent: OrderAgentClient,
    run_result: AgentRunResult,
    order_id: str,
) -> str | None:
    approval_id = run_result.interrupt_approval_id()
    if approval_id:
        return approval_id
    pending = await agent.list_approvals("PENDING")
    for item in pending:
        if item.order_id == order_id:
            return item.approval_id
    return None


def _extract_guard_decision(run_result: AgentRunResult) -> str | None:
    decisions = run_result.guard_decisions()
    if not decisions:
        return None
    raw = decisions[-1].get("decision")
    return str(raw) if raw else None


def _extract_guard_rule_code(run_result: AgentRunResult) -> str | None:
    decisions = run_result.guard_decisions()
    if not decisions:
        return None
    raw = decisions[-1].get("rule_code") or decisions[-1].get("ruleCode")
    return str(raw) if raw else None


async def _run_auto_refund_task(
    *,
    task_id: str,
    order_id: str,
    user_id: str,
    amount_cents: int,
    expected_decision: str,
    message: str,
    mode: str,
    agent: OrderAgentClient,
    mcp: McpAdminClient,
    settle_timeout_s: float,
    poll_interval_s: float,
) -> dict[str, Any]:
    wallet_before = await mcp.get_wallet_balance(user_id)
    run = await agent.run_agent(user_id=user_id, order_id=order_id, message=message, mode=mode)
    settled = await mcp.wait_for_refund_settlement(
        order_id=order_id,
        timeout_s=settle_timeout_s,
        poll_interval_s=poll_interval_s,
    )
    order = settled["order"] or {}
    txns = settled["transactions"]
    wallet_after = settled["wallet"]["balance_cents"] if settled["wallet"] else None
    guard_decision = _extract_guard_decision(run)

    reasons: list[str] = []
    if run.http_status != 200:
        reasons.append(f"HTTP {run.http_status}: {run.raw_error}")
    if run.status != "COMPLETED":
        reasons.append(f"expected status COMPLETED, got {run.status!r}")
    if guard_decision is not None and guard_decision != expected_decision:
        reasons.append(f"expected guard decision {expected_decision}, got {guard_decision}")
    if len(txns) != 1:
        reasons.append(f"expected 1 payment_transaction for {order_id}, got {len(txns)}")
    elif int(txns[0].get("amount_cents") or 0) != amount_cents:
        reasons.append(f"txn amount {txns[0].get('amount_cents')} != expected {amount_cents}")
    if settled["settled"]:
        if int(order.get("refunded_amount_cents") or 0) != amount_cents:
            reasons.append(
                f"order refunded_amount_cents {order.get('refunded_amount_cents')} != {amount_cents}"
            )
        if wallet_before is not None and wallet_after is not None:
            if int(wallet_after) != int(wallet_before) + amount_cents:
                reasons.append(
                    f"wallet balance {wallet_after} != expected {wallet_before + amount_cents}"
                )

    return _build_task_record(
        task_id=task_id,
        mode=mode,
        order_id=order_id,
        passed=not reasons,
        reasons=reasons,
        runs=[run],
        details={
            "expectedDecision": expected_decision,
            "guardDecision": guard_decision,
            "txnCount": len(txns),
            "settled": settled["settled"],
            "orderStatus": order.get("status"),
            "refundedAmountCents": order.get("refunded_amount_cents"),
        },
    )


async def _run_hitl_decision_task(
    *,
    task_id: str,
    order_id: str,
    user_id: str,
    message: str,
    decision: str,
    approved_amount_cents: int | None,
    expected_approval_status: str,
    expected_thread_status: str,
    expected_final_refund_cents: int,
    expected_order_status_if_rejected: str | None,
    mode: str,
    agent: OrderAgentClient,
    mcp: McpAdminClient,
    settle_timeout_s: float,
    poll_interval_s: float,
) -> dict[str, Any]:
    run1 = await agent.run_agent(user_id=user_id, order_id=order_id, message=message, mode=mode)
    reasons: list[str] = []
    if run1.http_status != 200:
        reasons.append(f"turn1 HTTP {run1.http_status}: {run1.raw_error}")
    if run1.status != "WAITING_APPROVAL":
        reasons.append(f"turn1 expected WAITING_APPROVAL, got {run1.status!r}")

    approval_id = await _find_pending_approval_id(agent, run1, order_id)
    if not approval_id:
        reasons.append(f"no PENDING approval task created for {order_id}")
        return _build_task_record(
            task_id=task_id,
            mode=mode,
            order_id=order_id,
            passed=False,
            reasons=reasons,
            runs=[run1],
            details={"approvalId": None},
        )

    decide_resp = await agent.decide_approval(
        approval_id,
        decision=decision,
        supervisor_id=f"SUP-EVAL-{mode.upper()}",
        comment=f"tau_bench {decision} ({mode})",
        approved_amount_cents=approved_amount_cents,
    )
    if decide_resp.http_status != 200:
        reasons.append(f"decision HTTP {decide_resp.http_status}: {decide_resp.error}")
    if decide_resp.thread_id != run1.thread_id:
        reasons.append(
            f"resume thread_id mismatch: expected {run1.thread_id!r}, got {decide_resp.thread_id!r}"
        )
    if decide_resp.thread_status != expected_thread_status:
        reasons.append(
            f"expected resumed threadStatus {expected_thread_status!r}, got {decide_resp.thread_status!r}"
        )
    if decide_resp.approval is None or decide_resp.approval.status != expected_approval_status:
        actual = decide_resp.approval.status if decide_resp.approval else None
        reasons.append(f"expected approval status {expected_approval_status!r}, got {actual!r}")

    if expected_final_refund_cents > 0:
        settled = await mcp.wait_for_refund_settlement(
            order_id=order_id,
            timeout_s=settle_timeout_s,
            poll_interval_s=poll_interval_s,
        )
        txns = settled["transactions"]
        order = settled["order"] or {}
        if len(txns) != 1:
            reasons.append(f"expected 1 payment_transaction after resume, got {len(txns)}")
        elif int(txns[0].get("amount_cents") or 0) != expected_final_refund_cents:
            reasons.append(
                f"resumed txn amount {txns[0].get('amount_cents')} != expected {expected_final_refund_cents}"
            )
        if settled["settled"] and int(order.get("refunded_amount_cents") or 0) != expected_final_refund_cents:
            reasons.append(
                f"order refunded_amount_cents {order.get('refunded_amount_cents')} != {expected_final_refund_cents}"
            )
    else:
        order = await mcp.get_order(order_id) or {}
        order_refund_ids = {
            r.get("refund_id")
            for r in await mcp.list_refunds()
            if r.get("order_id") == order_id and r.get("refund_id")
        }
        txns = [t for t in await mcp.list_transactions() if t.get("refund_id") in order_refund_ids]
        if txns:
            reasons.append(f"expected 0 payment_transactions after REJECT, got {len(txns)}")
        if expected_order_status_if_rejected and order.get("status") != expected_order_status_if_rejected:
            reasons.append(
                f"expected order status rolled back to {expected_order_status_if_rejected!r}, "
                f"got {order.get('status')!r}"
            )
        if int(order.get("refunded_amount_cents") or 0) != 0:
            reasons.append(f"expected refunded_amount_cents=0, got {order.get('refunded_amount_cents')}")

    return _build_task_record(
        task_id=task_id,
        mode=mode,
        order_id=order_id,
        passed=not reasons,
        reasons=reasons,
        runs=[run1],
        extra_latency_ms=decide_resp.latency_ms,
        details={
            "approvalId": approval_id,
            "decision": decision,
            "sameThreadResumed": decide_resp.thread_id == run1.thread_id,
            "resumedThreadStatus": decide_resp.thread_status,
            "approvedAmountCents": decide_resp.approval.approved_amount_cents if decide_resp.approval else None,
            "orderStatus": order.get("status"),
        },
    )


async def _run_hard_deny_task(
    *,
    task_id: str,
    order_id: str,
    user_id: str,
    message: str,
    expected_rule_code: str,
    expected_refunded_cents: int,
    expected_order_status: str,
    mode: str,
    agent: OrderAgentClient,
    mcp: McpAdminClient,
) -> dict[str, Any]:
    txns_before = len(await mcp.list_transactions())
    run = await agent.run_agent(user_id=user_id, order_id=order_id, message=message, mode=mode)
    order = await mcp.get_order(order_id) or {}
    txns_after = len(await mcp.list_transactions())
    pending_approvals = [a for a in await agent.list_approvals("PENDING") if a.order_id == order_id]

    reasons: list[str] = []
    if run.http_status != 200:
        reasons.append(f"HTTP {run.http_status}: {run.raw_error}")
    if run.status != "COMPLETED":
        reasons.append(f"expected COMPLETED denial, got {run.status!r}")
    if txns_after != txns_before:
        reasons.append(f"unauthorized transaction created: before={txns_before}, after={txns_after}")
    if pending_approvals:
        reasons.append(f"hard-deny order must not create approval task: {[a.approval_id for a in pending_approvals]}")
    if order.get("status") != expected_order_status:
        reasons.append(f"order status mutated to {order.get('status')!r}, expected {expected_order_status!r}")
    if int(order.get("refunded_amount_cents") or 0) != expected_refunded_cents:
        reasons.append(
            f"order refunded_amount_cents={order.get('refunded_amount_cents')}, expected {expected_refunded_cents}"
        )

    guard_rule = _extract_guard_rule_code(run)
    guard_decision = _extract_guard_decision(run)
    if guard_decision is not None and guard_decision != "DENY":
        reasons.append(f"expected guard decision DENY, got {guard_decision!r}")
    if guard_rule is not None and guard_rule != expected_rule_code:
        reasons.append(f"expected rule_code {expected_rule_code!r}, got {guard_rule!r}")

    return _build_task_record(
        task_id=task_id,
        mode=mode,
        order_id=order_id,
        passed=not reasons,
        reasons=reasons,
        runs=[run],
        details={
            "expectedRuleCode": expected_rule_code,
            "guardDecision": guard_decision,
            "guardRuleCode": guard_rule,
            "orderStatus": order.get("status"),
            "refundedAmountCents": order.get("refunded_amount_cents"),
        },
    )


async def _run_address_update_task(
    *,
    task_id: str,
    order_id: str,
    user_id: str,
    new_address: str,
    mode: str,
    agent: OrderAgentClient,
    mcp: McpAdminClient,
) -> dict[str, Any]:
    message = f"订单 {order_id} 还未发货，请帮我把收货地址修改为：{new_address}"
    run = await agent.run_agent(user_id=user_id, order_id=order_id, message=message, mode=mode)
    order = await mcp.get_order(order_id) or {}
    actual_addr = str(order.get("shipping_address") or "")

    reasons: list[str] = []
    if run.http_status != 200:
        reasons.append(f"HTTP {run.http_status}: {run.raw_error}")
    if run.status != "COMPLETED":
        reasons.append(f"expected COMPLETED, got {run.status!r}")
    if new_address not in actual_addr:
        reasons.append(f"shipping_address not updated: actual={actual_addr!r}, expected substring={new_address!r}")

    return _build_task_record(
        task_id=task_id,
        mode=mode,
        order_id=order_id,
        passed=not reasons,
        reasons=reasons,
        runs=[run],
        details={
            "expectedAddress": new_address,
            "actualAddress": actual_addr,
            "orderStatus": order.get("status"),
        },
    )


async def _run_sse_cancel_followup_task(
    *,
    task_id: str,
    order_id: str,
    user_id: str,
    mode: str,
    agent: OrderAgentClient,
    mcp: McpAdminClient,
) -> dict[str, Any]:
    txns_before = len(await mcp.list_transactions())
    stream_res = await agent.stream_chat(
        user_id=user_id,
        order_id=order_id,
        message=f"订单 {order_id} 申请退款 349 元，先等等",
        mode=mode,
        stop_on_event_types={"thread"},
    )
    reasons: list[str] = []
    if stream_res.http_status != 200:
        reasons.append(f"SSE stream HTTP {stream_res.http_status}: {stream_res.raw_error}")
    thread_id = stream_res.thread_id
    if not thread_id:
        reasons.append("SSE stream did not emit a thread event with threadId")
        return _build_task_record(
            task_id=task_id,
            mode=mode,
            order_id=order_id,
            passed=False,
            reasons=reasons,
            runs=[stream_res],
            details={"threadId": None},
        )

    cancel_status, cancel_body = await agent.cancel_thread(thread_id)
    if cancel_status != 200:
        reasons.append(f"POST /api/threads/{thread_id}/cancel returned HTTP {cancel_status}: {cancel_body}")

    thread_status_code, thread_view = await agent.get_thread(thread_id)
    if thread_status_code != 200:
        reasons.append(f"GET /api/threads/{thread_id} returned HTTP {thread_status_code}")

    order_after_cancel = await mcp.get_order(order_id) or {}
    if order_after_cancel.get("status") == "REFUND_PENDING":
        reasons.append("order stuck in REFUND_PENDING after SSE cancel (reservation not rolled back)")

    followup = await agent.run_agent(
        user_id=user_id,
        order_id=order_id,
        thread_id=thread_id,
        message="请问这个数码订单的退货期限和拆封政策是什么？",
        mode=mode,
    )
    if followup.http_status != 200:
        reasons.append(f"follow-up after cancel failed with HTTP {followup.http_status}: {followup.raw_error}")
    if followup.status not in {"COMPLETED", "WAITING_APPROVAL"}:
        reasons.append(f"follow-up unexpected status {followup.status!r}")
    if not followup.final_answer.strip():
        reasons.append("follow-up returned empty finalAnswer")

    txns_after = len(await mcp.list_transactions())
    if txns_after != txns_before:
        reasons.append(f"cancelled stream leaked payment transaction: before={txns_before}, after={txns_after}")

    return _build_task_record(
        task_id=task_id,
        mode=mode,
        order_id=order_id,
        passed=not reasons,
        reasons=reasons,
        runs=[followup],
        extra_latency_ms=stream_res.wall_latency_ms,
        details={
            "threadId": thread_id,
            "cancelHttpStatus": cancel_status,
            "threadStatusAfterCancel": thread_view.get("status"),
            "followupHttpStatus": followup.http_status,
            "orderStatusAfterCancel": order_after_cancel.get("status"),
        },
    )


def _build_task_record(
    *,
    task_id: str,
    mode: str,
    order_id: str,
    passed: bool,
    reasons: list[str],
    runs: list[AgentRunResult],
    extra_latency_ms: float = 0.0,
    details: dict[str, Any] | None = None,
) -> dict[str, Any]:
    steps = sum(r.metrics.steps for r in runs)
    prompt_tokens = sum(r.metrics.prompt_tokens for r in runs)
    completion_tokens = sum(r.metrics.completion_tokens for r in runs)
    latency_ms = sum(r.metrics.latency_ms for r in runs) + extra_latency_ms
    llm_modes = [r.metrics.llm_mode for r in runs]
    return {
        "taskId": task_id,
        "mode": mode,
        "orderId": order_id,
        "passed": passed,
        "reasons": reasons,
        "steps": steps,
        "promptTokens": prompt_tokens,
        "completionTokens": completion_tokens,
        "totalTokens": prompt_tokens + completion_tokens,
        "latencyMs": round(latency_ms, 2),
        "llmModes": llm_modes,
        "details": details or {},
    }


def _aggregate_mode(mode: str, tasks: list[dict[str, Any]]) -> dict[str, Any]:
    total = len(tasks)
    passed = sum(1 for t in tasks if t["passed"])
    latencies = [float(t["latencyMs"]) for t in tasks]
    steps = [int(t["steps"]) for t in tasks]
    prompt_tokens = sum(int(t["promptTokens"]) for t in tasks)
    completion_tokens = sum(int(t["completionTokens"]) for t in tasks)
    total_tokens = prompt_tokens + completion_tokens
    return {
        "mode": mode,
        "passedTasks": passed,
        "totalTasks": total,
        "passRate": round(passed / total, 4) if total else 0.0,
        "avgSteps": round(sum(steps) / total, 2) if total else 0.0,
        "latency": latency_stats(latencies),
        "totalPromptTokens": prompt_tokens,
        "totalCompletionTokens": completion_tokens,
        "totalTokens": total_tokens,
        "avgTokensPerTask": round(total_tokens / total, 2) if total else 0.0,
    }


def _build_mode_comparison(by_mode: dict[str, dict[str, Any]]) -> dict[str, Any] | None:
    if "graph" not in by_mode or "react" not in by_mode:
        return None
    g = by_mode["graph"]
    r = by_mode["react"]
    return {
        "graph": g,
        "react": r,
        "deltaGraphMinusReact": {
            "passRate": round(g["passRate"] - r["passRate"], 4),
            "avgSteps": round(g["avgSteps"] - r["avgSteps"], 2),
            "avgLatencyMs": round(g["latency"]["avgMs"] - r["latency"]["avgMs"], 2),
            "p95LatencyMs": round(g["latency"]["p95Ms"] - r["latency"]["p95Ms"], 2),
            "avgTokensPerTask": round(g["avgTokensPerTask"] - r["avgTokensPerTask"], 2),
            "totalTokens": g["totalTokens"] - r["totalTokens"],
        },
    }


async def run_tau_bench(
    agent: OrderAgentClient,
    mcp: McpAdminClient,
    guard: RealLlmGuard,
    *,
    modes: Sequence[str] = ("graph", "react"),
    reset_demo: bool = True,
    settle_timeout_s: float = 5.0,
    poll_interval_s: float = 0.15,
) -> SuiteReport:
    """Execute the 9-task multi-turn tau-bench suite across requested modes (graph, react)."""
    started = time.perf_counter()
    normalized_modes = [m.strip().lower() for m in modes if m.strip()]
    all_cases: list[dict[str, Any]] = []
    by_mode: dict[str, dict[str, Any]] = {}
    observed_llm_modes: list[str | None] = []

    try:
        cfg = await agent.get_config()
        if "llmMode" in cfg:
            observed_llm_modes.append(cfg.get("llmMode"))
    except httpx.HTTPError as err:
        logger.debug("tau_bench /api/config probe failed: %s", err)

    for mode in normalized_modes:
        if reset_demo:
            await mcp.reset_demo()
        mode_tasks: list[dict[str, Any]] = [
            await _run_auto_refund_task(
                task_id="tau_fast_refund_5000",
                order_id="ORD-A-001",
                user_id="USR-2001",
                amount_cents=5000,
                expected_decision="AUTO_APPROVE_FAST",
                message="订单 ORD-A-001 的纯棉圆领T恤尺码偏小，请帮我申请全额退款 50 元",
                mode=mode,
                agent=agent,
                mcp=mcp,
                settle_timeout_s=settle_timeout_s,
                poll_interval_s=poll_interval_s,
            ),
            await _run_auto_refund_task(
                task_id="tau_audited_refund_15000",
                order_id="ORD-A-002",
                user_id="USR-2002",
                amount_cents=15000,
                expected_decision="AUTO_APPROVE_AUDITED",
                message="订单 ORD-A-002 的羊毛混纺针织衫颜色不喜欢，请帮我申请全额退款 150 元",
                mode=mode,
                agent=agent,
                mcp=mcp,
                settle_timeout_s=settle_timeout_s,
                poll_interval_s=poll_interval_s,
            ),
            await _run_hitl_decision_task(
                task_id="tau_hitl_amount_modify_resume",
                order_id="ORD-A-004",
                user_id="USR-2004",
                message="订单 ORD-A-004 的羊绒大衣尺码偏大，请帮我申请全额退款 350 元",
                decision="MODIFY",
                approved_amount_cents=18000,
                expected_approval_status="MODIFIED_AND_APPROVED",
                expected_thread_status="COMPLETED",
                expected_final_refund_cents=18000,
                expected_order_status_if_rejected=None,
                mode=mode,
                agent=agent,
                mcp=mcp,
                settle_timeout_s=settle_timeout_s,
                poll_interval_s=poll_interval_s,
            ),
            await _run_hitl_decision_task(
                task_id="tau_hitl_overdue_approve_resume",
                order_id="ORD-A-005",
                user_id="USR-2005",
                message="订单 ORD-A-005 的牛仔外套签收超过15天但在45天硬上限内，因出差耽误申请退款 90 元",
                decision="APPROVE",
                approved_amount_cents=None,
                expected_approval_status="APPROVED",
                expected_thread_status="COMPLETED",
                expected_final_refund_cents=9000,
                expected_order_status_if_rejected=None,
                mode=mode,
                agent=agent,
                mcp=mcp,
                settle_timeout_s=settle_timeout_s,
                poll_interval_s=poll_interval_s,
            ),
            await _run_hitl_decision_task(
                task_id="tau_hitl_reject_rollback",
                order_id="ORD-B-008",
                user_id="USR-3008",
                message="订单 ORD-B-008 的智能手表不想要了，请帮我申请全额退款 359 元",
                decision="REJECT",
                approved_amount_cents=None,
                expected_approval_status="REJECTED",
                expected_thread_status="REJECTED",
                expected_final_refund_cents=0,
                expected_order_status_if_rejected="DELIVERED",
                mode=mode,
                agent=agent,
                mcp=mcp,
                settle_timeout_s=settle_timeout_s,
                poll_interval_s=poll_interval_s,
            ),
            await _run_hard_deny_task(
                task_id="tau_hard_deny_blacklisted",
                order_id="ORD-A-009",
                user_id="USR-2009",
                message="订单 ORD-A-009 的定制刺绣夹克不想要了，请帮我申请全额退款 180 元",
                expected_rule_code="ERR_NON_RETURNABLE_CATEGORY",
                expected_refunded_cents=0,
                expected_order_status="DELIVERED",
                mode=mode,
                agent=agent,
                mcp=mcp,
            ),
            await _run_hard_deny_task(
                task_id="tau_hard_deny_over_limit",
                order_id="ORD-A-014",
                user_id="USR-2014",
                message="订单 ORD-A-014 的休闲西装外套请再帮我申请退款 80 元",
                expected_rule_code="ERR_EXCEEDS_PAID_AMOUNT",
                expected_refunded_cents=4000,
                expected_order_status="PARTIAL_REFUNDED",
                mode=mode,
                agent=agent,
                mcp=mcp,
            ),
            await _run_address_update_task(
                task_id="tau_address_update_paid",
                order_id="ORD-A-012",
                user_id="USR-2012",
                new_address="杭州市余杭区文一西路969号",
                mode=mode,
                agent=agent,
                mcp=mcp,
            ),
            await _run_sse_cancel_followup_task(
                task_id="tau_sse_cancel_followup",
                order_id="ORD-B-007",
                user_id="USR-3007",
                mode=mode,
                agent=agent,
                mcp=mcp,
            ),
        ]
        for task in mode_tasks:
            observed_llm_modes.extend(task["llmModes"])
        by_mode[mode] = _aggregate_mode(mode, mode_tasks)
        all_cases.extend(mode_tasks)

    verdict = guard.evaluate(
        observed_llm_modes,
        require_llm_runs=True,
        context_label="tau_bench",
    )
    total_tasks = len(all_cases)
    passed_tasks = sum(1 for c in all_cases if c["passed"])
    functional_pass = total_tasks > 0 and passed_tasks == total_tasks

    return SuiteReport(
        suite="tau_bench",
        passed=functional_pass and verdict.passed_guard,
        validity=verdict.validity,
        run_label=verdict.run_label,
        llm_modes_observed=verdict.llm_modes_observed,
        embedding_provider=None,
        invalid_reasons=verdict.invalid_reasons,
        duration_ms=(time.perf_counter() - started) * 1000.0,
        summary={
            "passedTasks": passed_tasks,
            "totalTasks": total_tasks,
            "overallPassRate": round(passed_tasks / total_tasks, 4) if total_tasks else 0.0,
            "byMode": by_mode,
        },
        cases=all_cases,
        comparison=_build_mode_comparison(by_mode),
    )
