"""Data models matching order-agent-app and order-mcp-server JSON contracts."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any


def _as_int(value: Any, default: int = 0) -> int:
    if value is None or isinstance(value, bool):
        return default
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def _as_float(value: Any, default: float = 0.0) -> float:
    if value is None or isinstance(value, bool):
        return default
    try:
        return float(value)
    except (TypeError, ValueError):
        return default


def _as_optional_int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


@dataclass(slots=True)
class AgentStreamEvent:
    """Matches com.orderagent.common.dto.AgentStreamEvent."""

    type: str
    thread_id: str | None = None
    trace_id: str | None = None
    node: str | None = None
    content: str | None = None
    metadata: dict[str, Any] = field(default_factory=dict)
    timestamp: str | None = None

    @classmethod
    def from_dict(cls, payload: dict[str, Any]) -> AgentStreamEvent:
        meta = payload.get("metadata")
        return cls(
            type=str(payload.get("type") or ""),
            thread_id=payload.get("threadId"),
            trace_id=payload.get("traceId"),
            node=payload.get("node"),
            content=payload.get("content"),
            metadata=dict(meta) if isinstance(meta, dict) else {},
            timestamp=payload.get("timestamp"),
        )


@dataclass(slots=True)
class RunMetrics:
    """Matches AgentRunContext.metricsMap()."""

    prompt_tokens: int = 0
    completion_tokens: int = 0
    ttft_ms: float = 0.0
    latency_ms: float = 0.0
    llm_mode: str | None = None
    steps: int = 0

    @property
    def total_tokens(self) -> int:
        return self.prompt_tokens + self.completion_tokens

    @classmethod
    def from_dict(cls, payload: dict[str, Any] | None) -> RunMetrics:
        if not isinstance(payload, dict):
            return cls()
        raw_mode = payload.get("llmMode")
        if raw_mode is None:
            raw_mode = payload.get("llm_mode")
        return cls(
            prompt_tokens=_as_int(payload.get("promptTokens", payload.get("prompt_tokens"))),
            completion_tokens=_as_int(payload.get("completionTokens", payload.get("completion_tokens"))),
            ttft_ms=_as_float(payload.get("ttftMs", payload.get("ttft_ms"))),
            latency_ms=_as_float(payload.get("latencyMs", payload.get("latency_ms"))),
            llm_mode=str(raw_mode).strip() if raw_mode is not None else None,
            steps=_as_int(payload.get("steps")),
        )

    def to_dict(self) -> dict[str, Any]:
        return {
            "promptTokens": self.prompt_tokens,
            "completionTokens": self.completion_tokens,
            "totalTokens": self.total_tokens,
            "ttftMs": round(self.ttft_ms, 2),
            "latencyMs": round(self.latency_ms, 2),
            "llmMode": self.llm_mode,
            "steps": self.steps,
        }


@dataclass(slots=True)
class AgentRunResult:
    """Matches AgentRunResult from POST /api/agent/run or assembled from SSE stream."""

    thread_id: str | None
    status: str
    final_answer: str
    events: list[AgentStreamEvent] = field(default_factory=list)
    metrics: RunMetrics = field(default_factory=RunMetrics)
    http_status: int = 200
    raw_error: str | None = None
    wall_latency_ms: float = 0.0

    @classmethod
    def from_dict(cls, payload: dict[str, Any], *, http_status: int = 200, wall_latency_ms: float = 0.0) -> AgentRunResult:
        raw_events = payload.get("events") or []
        events = [AgentStreamEvent.from_dict(item) for item in raw_events if isinstance(item, dict)]
        metrics = RunMetrics.from_dict(payload.get("metrics"))
        if metrics.llm_mode is None:
            for event in reversed(events):
                if event.type == "metrics" and event.metadata.get("llmMode"):
                    metrics.llm_mode = str(event.metadata["llmMode"]).strip()
                    break
        if metrics.latency_ms <= 0.0 and wall_latency_ms > 0.0:
            metrics.latency_ms = wall_latency_ms
        return cls(
            thread_id=payload.get("threadId"),
            status=str(payload.get("status") or ""),
            final_answer=str(payload.get("finalAnswer") or ""),
            events=events,
            metrics=metrics,
            http_status=http_status,
            wall_latency_ms=wall_latency_ms,
        )

    def guard_decisions(self) -> list[dict[str, Any]]:
        return [dict(e.metadata) for e in self.events if e.type == "guard"]

    def citations(self) -> list[dict[str, Any]]:
        return [dict(e.metadata) for e in self.events if e.type == "citation"]

    def interrupt_approval_id(self) -> str | None:
        for event in self.events:
            if event.type == "interrupt":
                val = event.metadata.get("approval_id") or event.metadata.get("approvalId")
                if val:
                    return str(val)
        return None

    def tool_results(self, name: str | None = None) -> list[dict[str, Any]]:
        results = [dict(e.metadata) for e in self.events if e.type == "tool_result"]
        if name is None:
            return results
        return [r for r in results if r.get("name") == name]


@dataclass(slots=True)
class PolicyCitation:
    """Matches com.orderagent.common.dto.PolicyCitationDto."""

    clause_id: str
    shop_id: str
    policy_version: str
    effective_date: str
    title: str
    content_snippet: str
    score: float
    retrieval_mode: str

    @classmethod
    def from_dict(cls, payload: dict[str, Any]) -> PolicyCitation:
        eff = payload.get("effectiveDate", payload.get("effective_date", ""))
        if isinstance(eff, list) and len(eff) == 3:
            eff_str = f"{int(eff[0]):04d}-{int(eff[1]):02d}-{int(eff[2]):02d}"
        else:
            eff_str = str(eff or "")
        return cls(
            clause_id=str(payload.get("clauseId", payload.get("clause_id", ""))),
            shop_id=str(payload.get("shopId", payload.get("shop_id", ""))),
            policy_version=str(payload.get("policyVersion", payload.get("policy_version", ""))),
            effective_date=eff_str,
            title=str(payload.get("title", "")),
            content_snippet=str(payload.get("contentSnippet", payload.get("content_snippet", ""))),
            score=_as_float(payload.get("score")),
            retrieval_mode=str(payload.get("retrievalMode", payload.get("retrieval_mode", ""))),
        )


@dataclass(slots=True)
class ToolResponse:
    """Matches com.orderagent.mcp.gateway.ToolResponse."""

    ok: bool
    operation_id: str | None
    decision: str
    rule_code: str
    message: str
    data: dict[str, Any] = field(default_factory=dict)
    replayed: bool = False
    http_status: int = 200
    latency_ms: float = 0.0

    @classmethod
    def from_dict(cls, payload: dict[str, Any], *, http_status: int = 200, latency_ms: float = 0.0) -> ToolResponse:
        data = payload.get("data")
        return cls(
            ok=bool(payload.get("ok", False)),
            operation_id=payload.get("operation_id"),
            decision=str(payload.get("decision") or ""),
            rule_code=str(payload.get("rule_code") or ""),
            message=str(payload.get("message") or ""),
            data=dict(data) if isinstance(data, dict) else {},
            replayed=bool(payload.get("replayed", False)),
            http_status=http_status,
            latency_ms=latency_ms,
        )


@dataclass(slots=True)
class ApprovalTask:
    """Matches com.orderagent.common.dto.ApprovalTaskDto."""

    approval_id: str
    thread_id: str
    ticket_id: str
    order_id: str
    shop_id: str
    requested_amount_cents: int
    approved_amount_cents: int | None
    rule_code: str
    reason: str
    status: str
    supervisor_id: str | None = None
    supervisor_comment: str | None = None

    @classmethod
    def from_dict(cls, payload: dict[str, Any]) -> ApprovalTask:
        return cls(
            approval_id=str(payload.get("approvalId", payload.get("approval_id", ""))),
            thread_id=str(payload.get("threadId", payload.get("thread_id", ""))),
            ticket_id=str(payload.get("ticketId", payload.get("ticket_id", ""))),
            order_id=str(payload.get("orderId", payload.get("order_id", ""))),
            shop_id=str(payload.get("shopId", payload.get("shop_id", ""))),
            requested_amount_cents=_as_int(
                payload.get("requestedAmountCents", payload.get("requested_amount_cents"))
            ),
            approved_amount_cents=_as_optional_int(
                payload.get("approvedAmountCents", payload.get("approved_amount_cents"))
            ),
            rule_code=str(payload.get("ruleCode", payload.get("rule_code", ""))),
            reason=str(payload.get("reason", "")),
            status=str(payload.get("status", "")),
            supervisor_id=payload.get("supervisorId", payload.get("supervisor_id")),
            supervisor_comment=payload.get("supervisorComment", payload.get("supervisor_comment")),
        )


@dataclass(slots=True)
class ApprovalDecisionResponse:
    """Matches POST /api/approvals/{approvalId}/decision (200 or 409/4xx)."""

    http_status: int
    approval: ApprovalTask | None = None
    thread_id: str | None = None
    thread_status: str | None = None
    final_answer: str | None = None
    error: str | None = None
    latency_ms: float = 0.0

    @classmethod
    def from_dict(
        cls,
        payload: dict[str, Any],
        *,
        http_status: int,
        latency_ms: float = 0.0,
    ) -> ApprovalDecisionResponse:
        raw_approval = payload.get("approval")
        approval = ApprovalTask.from_dict(raw_approval) if isinstance(raw_approval, dict) else None
        return cls(
            http_status=http_status,
            approval=approval,
            thread_id=payload.get("threadId"),
            thread_status=payload.get("threadStatus"),
            final_answer=payload.get("finalAnswer"),
            error=payload.get("error"),
            latency_ms=latency_ms,
        )


@dataclass(slots=True)
class GuardVerdict:
    """Result of the anti-fake-score LLM & embedding verification guard."""

    validity: str
    run_label: str
    passed_guard: bool
    llm_modes_observed: list[str] = field(default_factory=list)
    embedding_provider: str | None = None
    invalid_reasons: list[str] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return {
            "validity": self.validity,
            "runLabel": self.run_label,
            "passedGuard": self.passed_guard,
            "llmModesObserved": list(self.llm_modes_observed),
            "embeddingProvider": self.embedding_provider,
            "invalidReasons": list(self.invalid_reasons),
        }


@dataclass(slots=True)
class SuiteReport:
    """Standardized output schema emitted by each of the 4 black-box suites."""

    suite: str
    passed: bool
    validity: str
    run_label: str
    summary: dict[str, Any] = field(default_factory=dict)
    cases: list[dict[str, Any]] = field(default_factory=list)
    comparison: dict[str, Any] | None = None
    llm_modes_observed: list[str] = field(default_factory=list)
    embedding_provider: str | None = None
    invalid_reasons: list[str] = field(default_factory=list)
    duration_ms: float = 0.0

    def to_dict(self) -> dict[str, Any]:
        result: dict[str, Any] = {
            "suite": self.suite,
            "passed": self.passed,
            "validity": self.validity,
            "runLabel": self.run_label,
            "llmModesObserved": list(self.llm_modes_observed),
            "embeddingProvider": self.embedding_provider,
            "invalidReasons": list(self.invalid_reasons),
            "durationMs": round(self.duration_ms, 2),
            "summary": self.summary,
            "cases": self.cases,
        }
        if self.comparison is not None:
            result["comparison"] = self.comparison
        return result
