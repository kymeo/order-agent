"""Unit tests for incremental and batch SSE parsing."""

from __future__ import annotations

import json

import httpx
import pytest

from order_agent_eval.client import OrderAgentClient
from order_agent_eval.sse import (
    SseIncrementalParser,
    extract_run_result_from_events,
    parse_sse_block,
    parse_sse_text,
)


def test_parse_sse_block_handles_multiline_comments_and_done() -> None:
    assert parse_sse_block(": heartbeat\n") is None
    assert parse_sse_block("data: [DONE]\n") is None
    assert parse_sse_block("data: not-valid-json\n") is None

    block = (
        "event: message\n"
        "id: 1\n"
        'data: {"type": "final",\n'
        'data:  "threadId": "th-001", "content": "退款完成", "metadata": {"status": "COMPLETED"}}'
    )
    ev = parse_sse_block(block)
    assert ev is not None
    assert ev.type == "final"
    assert ev.thread_id == "th-001"
    assert ev.content == "退款完成"
    assert ev.metadata["status"] == "COMPLETED"


def test_incremental_parser_across_tiny_chunks_and_crlf() -> None:
    payloads = [
        {"type": "thread", "threadId": "th-99", "node": "orchestrator", "content": "hi", "metadata": {}},
        {"type": "token", "threadId": "th-99", "node": "finalize", "content": "已秒退", "metadata": {}},
        {
            "type": "metrics",
            "threadId": "th-99",
            "node": "finalize",
            "content": None,
            "metadata": {"promptTokens": 120, "completionTokens": 30, "ttftMs": 15, "latencyMs": 88, "llmMode": "real", "steps": 4},
        },
    ]
    raw = "\r\n\r\n".join(f"data:{json.dumps(p, ensure_ascii=False)}" for p in payloads) + "\r\n\r\n"

    parser = SseIncrementalParser()
    collected = []
    # Feed 5 characters at a time across boundaries and multi-byte UTF-8 chars
    for idx in range(0, len(raw), 5):
        collected.extend(parser.feed(raw[idx : idx + 5]))
    collected.extend(parser.flush())

    assert [e.type for e in collected] == ["thread", "token", "metrics"]
    result = extract_run_result_from_events(collected)
    assert result.thread_id == "th-99"
    assert result.final_answer == "已秒退"
    assert result.metrics.llm_mode == "real"
    assert result.metrics.total_tokens == 150
    assert result.metrics.steps == 4


def test_parse_sse_text_handles_interrupt_and_cancelled() -> None:
    text = (
        'data: {"type":"thread","threadId":"th-2","metadata":{}}\n\n'
        'data: {"type":"interrupt","threadId":"th-2","metadata":{"approval_id":"AP-123"}}\n\n'
        'data: {"type":"cancelled","threadId":"th-2","content":"已取消","metadata":{"status":"CANCELLED"}}\n\n'
    )
    events = parse_sse_text(text)
    result = extract_run_result_from_events(events)
    assert result.interrupt_approval_id() == "AP-123"
    assert result.status == "CANCELLED"
    assert result.final_answer == "已取消"


@pytest.mark.asyncio
async def test_stream_chat_stops_early_on_thread_event() -> None:
    sse_body = (
        'data: {"type":"thread","threadId":"th-early","metadata":{"mode":"graph"}}\n\n'
        'data: {"type":"node","threadId":"th-early","node":"analyze","metadata":{"phase":"enter"}}\n\n'
        'data: {"type":"final","threadId":"th-early","content":"done","metadata":{"status":"COMPLETED"}}\n\n'
    )

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, content=sse_body.encode("utf-8"), headers={"content-type": "text/event-stream"})

    async with OrderAgentClient("http://test-agent", transport=httpx.MockTransport(handler)) as client:
        res = await client.stream_chat(
            user_id="USR-2001",
            order_id="ORD-A-001",
            message="退款",
            stop_on_event_types={"thread"},
        )
    assert res.thread_id == "th-early"
    assert [e.type for e in res.events] == ["thread"]
