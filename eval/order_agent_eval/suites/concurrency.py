"""Suite 3: 50-concurrency idempotent refund replay + concurrent approval double-click CAS race."""

from __future__ import annotations

import asyncio
import time
from typing import Any

from ..client import McpAdminClient, OrderAgentClient
from ..guard import RealLlmGuard
from ..metrics import latency_stats
from ..models import SuiteReport


async def _run_refund_replay_stress(
    mcp: McpAdminClient,
    *,
    concurrency: int,
    order_id: str,
    user_id: str,
    ticket_id: str,
    amount_cents: int,
    settle_timeout_s: float,
    poll_interval_s: float,
) -> dict[str, Any]:
    order_before = await mcp.get_order(order_id) or {}
    initial_refunded = int(order_before.get("refunded_amount_cents") or 0)
    wallet_before = await mcp.get_wallet_balance(user_id)

    async def _one_call() -> Any:
        return await mcp.submit_refund(
            ticket_id=ticket_id,
            order_id=order_id,
            amount_cents=amount_cents,
            reason="50并发幂等重放压测",
        )

    responses = await asyncio.gather(*(_one_call() for _ in range(concurrency)))
    latencies = [r.latency_ms for r in responses]
    ok_responses = [r for r in responses if r.http_status == 200 and r.ok]
    error_responses = [r for r in responses if r.http_status != 200 or not r.ok]
    first_exec_count = sum(1 for r in ok_responses if not r.replayed)
    replayed_count = sum(1 for r in ok_responses if r.replayed)
    lock_timeouts = sum(1 for r in error_responses if r.rule_code == "ERR_ORDER_LOCK_TIMEOUT")
    op_ids = {r.operation_id for r in ok_responses if r.operation_id}
    operation_id = next(iter(op_ids)) if len(op_ids) == 1 else None

    settled = await mcp.wait_for_refund_settlement(
        order_id=order_id,
        operation_id=operation_id,
        timeout_s=settle_timeout_s,
        poll_interval_s=poll_interval_s,
    )
    succeeded_ledger = [row for row in settled["ledger"] if row.get("status") == "SUCCEEDED"]
    txns = settled["transactions"]
    refunds = [
        r for r in settled["refunds"] if operation_id is None or r.get("operation_id") == operation_id
    ]
    order_after = settled["order"] or {}
    wallet_after = settled["wallet"]["balance_cents"] if settled["wallet"] else None
    dlq_rows = settled["dlq"]

    reasons: list[str] = []
    if error_responses:
        reasons.append(f"{len(error_responses)}/{concurrency} requests failed (lock_timeouts={lock_timeouts})")
    if len(op_ids) != 1:
        reasons.append(f"expected 1 shared operation_id across all responses, got {sorted(op_ids)}")
    if first_exec_count != 1:
        reasons.append(f"expected exactly 1 non-replayed execution, got {first_exec_count}")
    if replayed_count != concurrency - 1:
        reasons.append(f"expected exactly {concurrency - 1} replayed responses, got {replayed_count}")
    if len(succeeded_ledger) != 1:
        reasons.append(f"expected exactly 1 SUCCEEDED ledger entry, got {len(succeeded_ledger)}")
    if len(refunds) != 1:
        reasons.append(f"expected exactly 1 refund_record, got {len(refunds)}")
    if len(txns) != 1:
        reasons.append(f"expected exactly 1 payment_transaction, got {len(txns)}")
    elif int(txns[0].get("amount_cents") or 0) != amount_cents:
        reasons.append(f"payment_transaction amount {txns[0].get('amount_cents')} != {amount_cents}")
    if dlq_rows:
        reasons.append(f"unexpected DLQ rows for operation: {len(dlq_rows)}")
    if settled["settled"]:
        expected_refunded = initial_refunded + amount_cents
        if int(order_after.get("refunded_amount_cents") or 0) != expected_refunded:
            reasons.append(
                f"order refunded_amount_cents={order_after.get('refunded_amount_cents')} != {expected_refunded}"
            )
        if wallet_before is not None and wallet_after is not None:
            expected_wallet = wallet_before + amount_cents
            if int(wallet_after) != expected_wallet:
                reasons.append(f"wallet balance={wallet_after} != expected {expected_wallet}")

    return {
        "caseId": "refund_replay_50_concurrency",
        "passed": not reasons,
        "reasons": reasons,
        "concurrency": concurrency,
        "orderId": order_id,
        "operationId": operation_id,
        "firstExecutionCount": first_exec_count,
        "replayedCount": replayed_count,
        "errorCount": len(error_responses),
        "errorRate": round(len(error_responses) / concurrency, 4) if concurrency else 0.0,
        "lockTimeoutCount": lock_timeouts,
        "succeededLedgerCount": len(succeeded_ledger),
        "refundRecordCount": len(refunds),
        "paymentTransactionCount": len(txns),
        "dlqCount": len(dlq_rows),
        "settled": settled["settled"],
        "orderRefundedAmountCents": order_after.get("refunded_amount_cents"),
        "walletBalanceBeforeCents": wallet_before,
        "walletBalanceAfterCents": wallet_after,
        "latency": latency_stats(latencies),
    }


async def _run_approval_double_click_race(
    agent: OrderAgentClient,
    mcp: McpAdminClient,
    *,
    concurrency: int,
    order_id: str,
    user_id: str,
    requested_amount_cents: int,
    modified_amount_cents: int,
    settle_timeout_s: float,
    poll_interval_s: float,
) -> tuple[dict[str, Any], str | None]:
    setup_run = await agent.run_agent(
        user_id=user_id,
        order_id=order_id,
        message=f"高端护肤礼盒申请退款 {requested_amount_cents // 100} 元，未拆封退货",
        mode="graph",
    )
    approval_id = setup_run.interrupt_approval_id()
    if not approval_id:
        for item in await agent.list_approvals("PENDING"):
            if item.order_id == order_id:
                approval_id = item.approval_id
                break

    if not approval_id:
        return (
            {
                "caseId": "approval_double_click_cas_race",
                "passed": False,
                "reasons": [
                    f"setup failed to create PENDING approval for {order_id} (status={setup_run.status})"
                ],
                "concurrency": concurrency,
                "orderId": order_id,
                "approvalId": None,
                "winnerCount": 0,
                "conflict409Count": 0,
                "unexpectedErrorCount": concurrency,
                "errorRate": 1.0,
                "latency": latency_stats([]),
            },
            setup_run.metrics.llm_mode,
        )

    async def _decide_one(idx: int) -> Any:
        if idx % 2 == 0:
            return await agent.decide_approval(
                approval_id,
                decision="APPROVE",
                supervisor_id=f"SUP-RACE-{idx:02d}",
                comment=f"race approve #{idx}",
            )
        return await agent.decide_approval(
            approval_id,
            decision="MODIFY",
            supervisor_id=f"SUP-RACE-{idx:02d}",
            comment=f"race modify #{idx}",
            approved_amount_cents=modified_amount_cents,
        )

    responses = await asyncio.gather(*(_decide_one(i) for i in range(concurrency)))
    latencies = [r.latency_ms for r in responses]
    winners = [r for r in responses if r.http_status == 200]
    conflicts = [r for r in responses if r.http_status == 409]
    unexpected = [r for r in responses if r.http_status not in {200, 409}]

    settled = await mcp.wait_for_refund_settlement(
        order_id=order_id,
        timeout_s=settle_timeout_s,
        poll_interval_s=poll_interval_s,
    )
    txns = settled["transactions"]

    reasons: list[str] = []
    if len(winners) != 1:
        reasons.append(f"expected exactly 1 HTTP 200 CAS winner, got {len(winners)}")
    if len(conflicts) != concurrency - 1:
        reasons.append(f"expected exactly {concurrency - 1} HTTP 409 conflicts, got {len(conflicts)}")
    if unexpected:
        reasons.append(f"unexpected HTTP statuses: {[r.http_status for r in unexpected]}")

    winner_amount: int | None = None
    winner_status: str | None = None
    if len(winners) == 1 and winners[0].approval is not None:
        winner_status = winners[0].approval.status
        winner_amount = (
            winners[0].approval.approved_amount_cents
            if winners[0].approval.approved_amount_cents is not None
            else winners[0].approval.requested_amount_cents
        )
        for c in conflicts:
            if c.approval is None:
                reasons.append("409 conflict response missing existing approval payload")
                break
            if c.approval.status != winner_status:
                reasons.append(
                    f"409 conflict approval status {c.approval.status!r} != winner status {winner_status!r}"
                )
                break

    if len(txns) != 1:
        reasons.append(f"expected exactly 1 payment_transaction after CAS race, got {len(txns)}")
    elif winner_amount is not None and int(txns[0].get("amount_cents") or 0) != winner_amount:
        reasons.append(
            f"payment_transaction amount {txns[0].get('amount_cents')} != winner approved amount {winner_amount}"
        )

    return (
        {
            "caseId": "approval_double_click_cas_race",
            "passed": not reasons,
            "reasons": reasons,
            "concurrency": concurrency,
            "orderId": order_id,
            "approvalId": approval_id,
            "winnerCount": len(winners),
            "winnerStatus": winner_status,
            "winnerApprovedAmountCents": winner_amount,
            "conflict409Count": len(conflicts),
            "unexpectedErrorCount": len(unexpected),
            "errorRate": round(len(unexpected) / concurrency, 4) if concurrency else 0.0,
            "paymentTransactionCount": len(txns),
            "settled": settled["settled"],
            "latency": latency_stats(latencies),
        },
        setup_run.metrics.llm_mode,
    )


async def run_concurrency_suite(
    agent: OrderAgentClient,
    mcp: McpAdminClient,
    guard: RealLlmGuard,
    *,
    refund_concurrency: int = 50,
    approval_concurrency: int = 12,
    include_approval_race: bool = True,
    reset_demo: bool = True,
    settle_timeout_s: float = 5.0,
    poll_interval_s: float = 0.15,
) -> SuiteReport:
    """Execute 50-concurrency refund replay stress test + concurrent approval CAS double-click race."""
    started = time.perf_counter()
    if reset_demo:
        await mcp.reset_demo()

    refund_case = await _run_refund_replay_stress(
        mcp,
        concurrency=refund_concurrency,
        order_id="ORD-A-020",
        user_id="USR-2020",
        ticket_id="TK-STRESS-50",
        amount_cents=3200,
        settle_timeout_s=settle_timeout_s,
        poll_interval_s=poll_interval_s,
    )

    cases: list[dict[str, Any]] = [refund_case]
    observed_llm_modes: list[str | None] = []
    approval_case: dict[str, Any] | None = None

    if include_approval_race:
        approval_case, setup_llm_mode = await _run_approval_double_click_race(
            agent,
            mcp,
            concurrency=approval_concurrency,
            order_id="ORD-C-011",
            user_id="USR-4011",
            requested_amount_cents=26800,
            modified_amount_cents=15000,
            settle_timeout_s=settle_timeout_s,
            poll_interval_s=poll_interval_s,
        )
        cases.append(approval_case)
        if setup_llm_mode is not None:
            observed_llm_modes.append(setup_llm_mode)

    verdict = guard.evaluate(
        observed_llm_modes,
        require_llm_runs=False,
        context_label="concurrency",
    )
    functional_pass = all(c["passed"] for c in cases)

    summary: dict[str, Any] = {
        "refundReplay": {
            "passed": refund_case["passed"],
            "concurrency": refund_case["concurrency"],
            "succeededLedgerCount": refund_case["succeededLedgerCount"],
            "replayedCount": refund_case["replayedCount"],
            "errorRate": refund_case["errorRate"],
            "lockTimeoutCount": refund_case["lockTimeoutCount"],
            "latency": refund_case["latency"],
        }
    }
    if approval_case is not None:
        summary["approvalDoubleClickRace"] = {
            "passed": approval_case["passed"],
            "concurrency": approval_case["concurrency"],
            "winnerCount": approval_case["winnerCount"],
            "conflict409Count": approval_case["conflict409Count"],
            "errorRate": approval_case["errorRate"],
            "paymentTransactionCount": approval_case.get("paymentTransactionCount", 0),
            "latency": approval_case["latency"],
        }

    return SuiteReport(
        suite="concurrency",
        passed=functional_pass and verdict.passed_guard,
        validity=verdict.validity,
        run_label=verdict.run_label,
        llm_modes_observed=verdict.llm_modes_observed,
        embedding_provider=None,
        invalid_reasons=verdict.invalid_reasons,
        duration_ms=(time.perf_counter() - started) * 1000.0,
        summary=summary,
        cases=cases,
    )
