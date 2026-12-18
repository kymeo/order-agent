"""Statistical and information-retrieval metric helpers."""

from __future__ import annotations

import math
from collections.abc import Sequence


def percentile(values: Sequence[float], p: float) -> float:
    """Compute linear-interpolated percentile p in [0, 100] over values."""
    if not values:
        return 0.0
    if p <= 0.0:
        return float(min(values))
    if p >= 100.0:
        return float(max(values))
    ordered = sorted(float(v) for v in values)
    n = len(ordered)
    if n == 1:
        return ordered[0]
    rank = (p / 100.0) * (n - 1)
    low = math.floor(rank)
    high = math.ceil(rank)
    if low == high:
        return ordered[low]
    weight = rank - low
    return ordered[low] + (ordered[high] - ordered[low]) * weight


def latency_stats(latencies_ms: Sequence[float]) -> dict[str, float | int]:
    """Summarize latencies in milliseconds with p50/p95/p99."""
    if not latencies_ms:
        return {
            "count": 0,
            "minMs": 0.0,
            "avgMs": 0.0,
            "p50Ms": 0.0,
            "p95Ms": 0.0,
            "p99Ms": 0.0,
            "maxMs": 0.0,
        }
    vals = [float(v) for v in latencies_ms]
    return {
        "count": len(vals),
        "minMs": round(min(vals), 2),
        "avgMs": round(sum(vals) / len(vals), 2),
        "p50Ms": round(percentile(vals, 50.0), 2),
        "p95Ms": round(percentile(vals, 95.0), 2),
        "p99Ms": round(percentile(vals, 99.0), 2),
        "maxMs": round(max(vals), 2),
    }


def hit_at_k(retrieved: Sequence[str], expected: Sequence[str], k: int) -> float:
    """Return 1.0 if any expected clause_id appears in retrieved[:k], else 0.0."""
    if not expected or k <= 0:
        return 0.0
    expected_set = set(expected)
    return 1.0 if any(item in expected_set for item in retrieved[:k]) else 0.0


def recall_at_k(retrieved: Sequence[str], expected: Sequence[str], k: int) -> float:
    """Return |retrieved[:k] ∩ expected| / |expected|."""
    if not expected or k <= 0:
        return 0.0
    expected_set = set(expected)
    hits = len(expected_set.intersection(retrieved[:k]))
    return hits / len(expected_set)


def reciprocal_rank(retrieved: Sequence[str], expected: Sequence[str]) -> float:
    """Return 1 / rank (1-indexed) of the first expected clause_id, or 0.0."""
    if not expected:
        return 0.0
    expected_set = set(expected)
    for idx, item in enumerate(retrieved, start=1):
        if item in expected_set:
            return 1.0 / idx
    return 0.0
