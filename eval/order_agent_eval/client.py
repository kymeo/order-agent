"""Async HTTP + SSE clients for order-agent-app (:8080) and order-mcp-server (:8081)."""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Collection
from typing import Any
from urllib.parse import urlsplit

import httpx

logger = logging.getLogger(__name__)

from .models import (
    AgentRunResult,
    AgentStreamEvent,
    ApprovalDecisionResponse,
    ApprovalTask,
    PolicyCitation,
    ToolResponse,
)
from .sse import SseIncrementalParser, extract_run_result_from_events, parse_sse_text

_LOCALHOST_HOSTS = frozenset({"localhost", "127.0.0.1", "::1"})


def _should_trust_env(base_url: str) -> bool:
    """Disable env proxy inheritance for localhost targets so local SOCKS proxies do not interfere."""
    host = (urlsplit(base_url).hostname or "").strip().lower().rstrip(".")
    return host not in _LOCALHOST_HOSTS


class OrderAgentClient:
    """Async black-box HTTP/SSE client for order-agent-app."""

    def __init__(
        self,
        base_url: str = "http://localhost:8080",
        *,
        timeout: float = 60.0,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self._client = httpx.AsyncClient(
            base_url=self.base_url,
            timeout=httpx.Timeout(timeout),
            transport=transport,
            trust_env=_should_trust_env(self.base_url),
        )

    async def aclose(self) -> None:
        await self._client.aclose()

    async def __aenter__(self) -> OrderAgentClient:
        return self

    async def __aexit__(self, *_: object) -> None:
        await self.aclose()

    async def get_config(self) -> dict[str, Any]:
        response = await self._client.get("/api/config")
        response.raise_for_status()
        data = response.json()
        return data if isinstance(data, dict) else {}

    async def run_agent(
        self,
        *,
        user_id: str,
        message: str,
        order_id: str | None = None,
        thread_id: str | None = None,
        ticket_id: str | None = None,
        mode: str = "graph",
    ) -> AgentRunResult:
        payload: dict[str, Any] = {
            "userId": user_id,
            "message": message,
            "mode": mode,
        }
        if order_id is not None:
            payload["orderId"] = order_id
        if thread_id is not None:
            payload["threadId"] = thread_id
        if ticket_id is not None:
            payload["ticketId"] = ticket_id

        started = time.perf_counter()
        response = await self._client.post("/api/agent/run", json=payload)
        elapsed_ms = (time.perf_counter() - started) * 1000.0
        if response.status_code != 200:
            error_msg = _extract_error(response)
            return AgentRunResult(
                thread_id=thread_id,
                status="HTTP_ERROR",
                final_answer="",
                http_status=response.status_code,
                raw_error=error_msg,
                wall_latency_ms=elapsed_ms,
            )
        return AgentRunResult.from_dict(
            response.json(),
            http_status=response.status_code,
            wall_latency_ms=elapsed_ms,
        )

    async def stream_chat(
        self,
        *,
        user_id: str,
        message: str,
        order_id: str | None = None,
        thread_id: str | None = None,
        ticket_id: str | None = None,
        mode: str = "graph",
        stop_on_event_types: Collection[str] | None = None,
        max_events: int | None = None,
    ) -> AgentRunResult:
        """Stream POST /api/chat/stream; optionally abort early after matching event type(s)."""
        payload: dict[str, Any] = {
            "userId": user_id,
            "message": message,
            "mode": mode,
        }
        if order_id is not None:
            payload["orderId"] = order_id
        if thread_id is not None:
            payload["threadId"] = thread_id
        if ticket_id is not None:
            payload["ticketId"] = ticket_id

        stop_set = set(stop_on_event_types) if stop_on_event_types else set()
        parser = SseIncrementalParser()
        events: list[AgentStreamEvent] = []
        started = time.perf_counter()

        async with self._client.stream(
            "POST",
            "/api/chat/stream",
            json=payload,
            headers={"Accept": "text/event-stream"},
        ) as response:
            if response.status_code != 200:
                await response.aread()
                elapsed_ms = (time.perf_counter() - started) * 1000.0
                return AgentRunResult(
                    thread_id=thread_id,
                    status="HTTP_ERROR",
                    final_answer="",
                    http_status=response.status_code,
                    raw_error=_extract_error(response),
                    wall_latency_ms=elapsed_ms,
                )

            stopped_early = False
            async for chunk in response.aiter_text():
                for event in parser.feed(chunk):
                    events.append(event)
                    if stop_set and event.type in stop_set:
                        stopped_early = True
                        break
                    if max_events is not None and len(events) >= max_events:
                        stopped_early = True
                        break
                if stopped_early:
                    break
            if not stopped_early:
                events.extend(parser.flush())

        elapsed_ms = (time.perf_counter() - started) * 1000.0
        return extract_run_result_from_events(
            events,
            http_status=200,
            wall_latency_ms=elapsed_ms,
        )

    async def get_thread(self, thread_id: str) -> tuple[int, dict[str, Any]]:
        response = await self._client.get(f"/api/threads/{thread_id}")
        return response.status_code, _safe_json_dict(response)

    async def get_thread_events(self, thread_id: str) -> list[AgentStreamEvent]:
        response = await self._client.get(
            f"/api/threads/{thread_id}/events",
            headers={"Accept": "text/event-stream"},
        )
        response.raise_for_status()
        return parse_sse_text(response.text)

    async def cancel_thread(self, thread_id: str) -> tuple[int, dict[str, Any]]:
        response = await self._client.post(f"/api/threads/{thread_id}/cancel")
        return response.status_code, _safe_json_dict(response)

    async def list_approvals(self, status: str = "PENDING") -> list[ApprovalTask]:
        response = await self._client.get("/api/approvals", params={"status": status})
        response.raise_for_status()
        data = response.json()
        if not isinstance(data, list):
            return []
        return [ApprovalTask.from_dict(item) for item in data if isinstance(item, dict)]

    async def decide_approval(
        self,
        approval_id: str,
        *,
        decision: str,
        supervisor_id: str = "SUP-EVAL",
        comment: str = "",
        approved_amount_cents: int | None = None,
    ) -> ApprovalDecisionResponse:
        payload: dict[str, Any] = {
            "decision": decision,
            "supervisorId": supervisor_id,
            "comment": comment,
        }
        if approved_amount_cents is not None:
            payload["approvedAmountCents"] = approved_amount_cents

        started = time.perf_counter()
        response = await self._client.post(f"/api/approvals/{approval_id}/decision", json=payload)
        elapsed_ms = (time.perf_counter() - started) * 1000.0
        return ApprovalDecisionResponse.from_dict(
            _safe_json_dict(response),
            http_status=response.status_code,
            latency_ms=elapsed_ms,
        )

    async def rag_search(
        self,
        *,
        query: str,
        shop_id: str,
        order_date: str,
        mode: str = "hybrid",
        top_k: int = 5,
    ) -> list[PolicyCitation]:
        payload = {
            "query": query,
            "shopId": shop_id,
            "orderDate": order_date,
            "mode": mode,
            "topK": top_k,
        }
        response = await self._client.post("/api/rag/search", json=payload)
        response.raise_for_status()
        data = response.json()
        if not isinstance(data, list):
            return []
        return [PolicyCitation.from_dict(item) for item in data if isinstance(item, dict)]

    async def rag_ingest(self) -> dict[str, Any]:
        response = await self._client.post("/api/rag/ingest")
        response.raise_for_status()
        return _safe_json_dict(response)

    async def probe_embedding_provider(self) -> str:
        """Discover active embedding provider from /api/config or idempotent /api/rag/ingest."""
        try:
            cfg = await self.get_config()
            for key in ("embeddingProvider", "embedding_provider", "ragEmbeddingProvider"):
                val = cfg.get(key)
                if isinstance(val, str) and val.strip():
                    return val.strip()
        except httpx.HTTPError as err:
            logger.debug("GET /api/config failed while probing embeddingProvider: %s", err)
        try:
            report = await self.rag_ingest()
            val = report.get("provider") or report.get("embeddingProvider")
            if isinstance(val, str) and val.strip():
                return val.strip()
        except httpx.HTTPError as err:
            logger.debug("POST /api/rag/ingest failed while probing embeddingProvider: %s", err)
        return "unknown"


class McpAdminClient:
    """Async client for order-mcp-server REST write gateway and admin read verification."""

    def __init__(
        self,
        base_url: str = "http://localhost:8081",
        *,
        timeout: float = 30.0,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self._client = httpx.AsyncClient(
            base_url=self.base_url,
            timeout=httpx.Timeout(timeout),
            transport=transport,
            trust_env=_should_trust_env(self.base_url),
        )

    async def aclose(self) -> None:
        await self._client.aclose()

    async def __aenter__(self) -> McpAdminClient:
        return self

    async def __aexit__(self, *_: object) -> None:
        await self.aclose()

    async def submit_refund(
        self,
        *,
        ticket_id: str,
        order_id: str,
        amount_cents: int,
        reason: str,
        approval_id: str | None = None,
    ) -> ToolResponse:
        payload: dict[str, Any] = {
            "ticket_id": ticket_id,
            "order_id": order_id,
            "amount_cents": amount_cents,
            "reason": reason,
        }
        if approval_id is not None:
            payload["approval_id"] = approval_id
        started = time.perf_counter()
        response = await self._client.post("/api/refunds", json=payload)
        elapsed_ms = (time.perf_counter() - started) * 1000.0
        body = _safe_json_dict(response)
        if response.status_code != 200:
            return ToolResponse(
                ok=False,
                operation_id=body.get("operation_id"),
                decision="ERROR",
                rule_code=f"HTTP_{response.status_code}",
                message=str(body.get("error") or body.get("message") or response.text),
                data=body,
                replayed=False,
                http_status=response.status_code,
                latency_ms=elapsed_ms,
            )
        return ToolResponse.from_dict(body, http_status=response.status_code, latency_ms=elapsed_ms)

    async def submit_refund_raw(self, payload: dict[str, Any]) -> tuple[int, dict[str, Any], float]:
        started = time.perf_counter()
        response = await self._client.post("/api/refunds", json=payload)
        elapsed_ms = (time.perf_counter() - started) * 1000.0
        return response.status_code, _safe_json_dict(response), elapsed_ms

    async def list_orders(self, limit: int = 500) -> list[dict[str, Any]]:
        return await self._admin_list("orders", limit)

    async def get_order(self, order_id: str) -> dict[str, Any] | None:
        for row in await self.list_orders():
            if row.get("order_id") == order_id:
                return row
        return None

    async def list_refunds(self, limit: int = 500) -> list[dict[str, Any]]:
        return await self._admin_list("refunds", limit)

    async def list_ledger(self, limit: int = 500) -> list[dict[str, Any]]:
        return await self._admin_list("ledger", limit)

    async def list_transactions(self, limit: int = 500) -> list[dict[str, Any]]:
        return await self._admin_list("transactions", limit)

    async def list_wallets(self, limit: int = 500) -> list[dict[str, Any]]:
        return await self._admin_list("wallets", limit)

    async def get_wallet_balance(self, user_id: str) -> int | None:
        for row in await self.list_wallets():
            if row.get("user_id") == user_id:
                val = row.get("balance_cents")
                return int(val) if val is not None else 0
        return None

    async def list_approvals(self, limit: int = 500) -> list[dict[str, Any]]:
        return await self._admin_list("approvals", limit)

    async def list_dlq(self, limit: int = 500) -> list[dict[str, Any]]:
        return await self._admin_list("dlq", limit)

    async def reset_demo(self) -> dict[str, Any]:
        response = await self._client.post("/api/admin/demo/reset")
        response.raise_for_status()
        return _safe_json_dict(response)

    async def wait_for_refund_settlement(
        self,
        *,
        order_id: str,
        operation_id: str | None = None,
        timeout_s: float = 5.0,
        poll_interval_s: float = 0.15,
    ) -> dict[str, Any]:
        """Poll admin endpoints until async Redis callback settles (or timeout expires)."""
        deadline = time.monotonic() + max(0.0, timeout_s)
        while True:
            orders, refunds, txns, ledger, wallets, dlq = await asyncio.gather(
                self.list_orders(),
                self.list_refunds(),
                self.list_transactions(),
                self.list_ledger(),
                self.list_wallets(),
                self.list_dlq(),
            )
            order = next((o for o in orders if o.get("order_id") == order_id), None)
            order_refunds = [r for r in refunds if r.get("order_id") == order_id]
            refund_ids = {r.get("refund_id") for r in order_refunds if r.get("refund_id")}
            order_txns = [
                t
                for t in txns
                if (operation_id and t.get("operation_id") == operation_id)
                or (t.get("refund_id") in refund_ids)
            ]
            op_ledger = [
                row
                for row in ledger
                if (operation_id and row.get("operation_id") == operation_id)
                or (operation_id is None and row.get("order_id") == order_id)
            ]
            op_dlq = [
                row for row in dlq if operation_id is not None and row.get("operation_id") == operation_id
            ]
            user_id = order.get("user_id") if order else None
            wallet = next((w for w in wallets if user_id and w.get("user_id") == user_id), None)

            settled = bool(order_txns) and all(t.get("status") == "SUCCEEDED" for t in order_txns)
            if settled or time.monotonic() >= deadline:
                return {
                    "settled": settled,
                    "order": order,
                    "refunds": order_refunds,
                    "transactions": order_txns,
                    "ledger": op_ledger,
                    "wallet": wallet,
                    "dlq": op_dlq,
                }
            if poll_interval_s > 0:
                await asyncio.sleep(poll_interval_s)

    async def _admin_list(self, resource: str, limit: int) -> list[dict[str, Any]]:
        response = await self._client.get(f"/api/admin/{resource}", params={"limit": limit})
        response.raise_for_status()
        data = response.json()
        return [item for item in data if isinstance(item, dict)] if isinstance(data, list) else []


def _safe_json_dict(response: httpx.Response) -> dict[str, Any]:
    try:
        data = response.json()
        return data if isinstance(data, dict) else {"value": data}
    except ValueError:
        return {"raw": response.text}


def _extract_error(response: httpx.Response) -> str:
    body = _safe_json_dict(response)
    return str(body.get("error") or body.get("message") or response.text or f"HTTP {response.status_code}")
