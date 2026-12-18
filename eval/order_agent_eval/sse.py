"""Incremental and batch SSE parser for order-agent-app AgentStreamEvent streams."""

from __future__ import annotations

import json
import re
from typing import Any

from .models import AgentRunResult, AgentStreamEvent, RunMetrics

_BOUNDARY_RE = re.compile(r"\r?\n\r?\n")


def parse_sse_block(block: str) -> AgentStreamEvent | None:
    """Parse one SSE event block into an AgentStreamEvent, or None for comments/heartbeats/empty."""
    if not block or not block.strip():
        return None
    data_lines: list[str] = []
    for raw_line in block.splitlines():
        line = raw_line.rstrip("\r")
        if not line or line.startswith(":"):
            continue
        if line.startswith("data:"):
            payload = line[5:]
            if payload.startswith(" "):
                payload = payload[1:]
            data_lines.append(payload)
    if not data_lines:
        return None
    joined = "\n".join(data_lines).strip()
    if not joined or joined == "[DONE]":
        return None
    try:
        parsed: Any = json.loads(joined)
    except json.JSONDecodeError:
        return None
    if not isinstance(parsed, dict) or not parsed.get("type"):
        return None
    return AgentStreamEvent.from_dict(parsed)


def parse_sse_text(text: str) -> list[AgentStreamEvent]:
    """Parse a complete SSE text payload into ordered AgentStreamEvent objects."""
    parser = SseIncrementalParser()
    events = parser.feed(text)
    events.extend(parser.flush())
    return events


class SseIncrementalParser:
    """Stateful chunked SSE parser handling arbitrary chunk boundaries and CRLF/LF delimiters."""

    def __init__(self) -> None:
        self._buffer = ""

    def feed(self, chunk: str) -> list[AgentStreamEvent]:
        if not chunk:
            return []
        self._buffer += chunk
        events: list[AgentStreamEvent] = []
        while True:
            match = _BOUNDARY_RE.search(self._buffer)
            if match is None:
                break
            block = self._buffer[: match.start()]
            self._buffer = self._buffer[match.end() :]
            event = parse_sse_block(block)
            if event is not None:
                events.append(event)
        return events

    def flush(self) -> list[AgentStreamEvent]:
        if not self._buffer.strip():
            self._buffer = ""
            return []
        event = parse_sse_block(self._buffer)
        self._buffer = ""
        return [event] if event is not None else []


def extract_run_result_from_events(
    events: list[AgentStreamEvent],
    *,
    http_status: int = 200,
    wall_latency_ms: float = 0.0,
) -> AgentRunResult:
    """Reconstruct an AgentRunResult from streamed SSE events."""
    thread_id: str | None = None
    status = ""
    final_answer = ""
    token_chunks: list[str] = []
    metrics = RunMetrics()

    for event in events:
        if event.thread_id and thread_id is None:
            thread_id = event.thread_id
        if event.type == "token" and event.content:
            token_chunks.append(event.content)
        elif event.type == "interrupt":
            if not status:
                status = "WAITING_APPROVAL"
        elif event.type == "final":
            status = str(event.metadata.get("status") or status or "COMPLETED")
            if event.content:
                final_answer = event.content
        elif event.type == "cancelled":
            status = str(event.metadata.get("status") or "CANCELLED")
            if event.content and not final_answer:
                final_answer = event.content
        elif event.type == "error":
            status = str(event.metadata.get("status") or "FAILED")
            if event.content:
                final_answer = event.content
        elif event.type == "metrics":
            metrics = RunMetrics.from_dict(event.metadata)

    if not final_answer and token_chunks:
        final_answer = "".join(token_chunks)
    if not status:
        status = "COMPLETED" if http_status == 200 else "FAILED"
    if metrics.latency_ms <= 0.0 and wall_latency_ms > 0.0:
        metrics.latency_ms = wall_latency_ms
    return AgentRunResult(
        thread_id=thread_id,
        status=status,
        final_answer=final_answer,
        events=list(events),
        metrics=metrics,
        http_status=http_status,
        wall_latency_ms=wall_latency_ms,
    )
