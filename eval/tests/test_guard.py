"""Unit tests for RealLlmGuard (anti-fake-score enforcement)."""

from __future__ import annotations

import pytest

from order_agent_eval.guard import (
    RUN_LABEL_INVALID,
    RUN_LABEL_REAL,
    RUN_LABEL_SMOKE,
    VALIDITY_INVALID_OFFLINE,
    VALIDITY_OFFLINE_SMOKE,
    VALIDITY_REAL_VERIFIED,
    RealLlmGuard,
    is_hash_embedding,
    is_real_llm_mode,
)


@pytest.mark.parametrize("provider", ["openai", "openai:text-embedding-v4", "minimax", "minimax:embo-01", "dashscope"])
def test_real_embedding_providers_are_accepted(provider: str) -> None:
    assert is_hash_embedding(provider) is False
    guard = RealLlmGuard(require_real_llm=True)
    verdict = guard.evaluate(
        ["real", "real"],
        require_llm_runs=True,
        embedding_provider=provider,
        require_real_embedding=True,
        context_label="ragas",
    )
    assert verdict.passed_guard is True
    assert verdict.validity == VALIDITY_REAL_VERIFIED
    assert verdict.run_label == RUN_LABEL_REAL
    assert verdict.invalid_reasons == []


@pytest.mark.parametrize("provider", ["hash", "HASH", "hashing", "hash-fallback", "offline", "unknown", "", None])
def test_hash_or_missing_embedding_rejected_in_strict_mode(provider: str | None) -> None:
    assert is_hash_embedding(provider) is True
    guard = RealLlmGuard(require_real_llm=True)
    verdict = guard.evaluate(
        ["real"],
        require_llm_runs=True,
        embedding_provider=provider,
        require_real_embedding=True,
        context_label="ragas",
    )
    assert verdict.passed_guard is False
    assert verdict.validity == VALIDITY_INVALID_OFFLINE
    assert verdict.run_label == RUN_LABEL_INVALID
    assert any("embeddingProvider" in r for r in verdict.invalid_reasons)


def test_offline_rule_or_mixed_fallback_rejected_in_strict_mode() -> None:
    assert is_real_llm_mode("real") is True
    assert is_real_llm_mode("offline-rule") is False
    assert is_real_llm_mode(None) is False

    guard = RealLlmGuard(require_real_llm=True)
    verdict = guard.evaluate(["real", "offline-rule"], require_llm_runs=True, context_label="tau_bench")
    assert verdict.passed_guard is False
    assert verdict.validity == VALIDITY_INVALID_OFFLINE
    assert verdict.run_label == RUN_LABEL_INVALID
    assert "offline-rule" in verdict.llm_modes_observed
    assert any("offline-rule" in r for r in verdict.invalid_reasons)


def test_allow_offline_smoke_always_labels_offline_smoke() -> None:
    guard = RealLlmGuard(require_real_llm=False)
    v_offline = guard.evaluate(
        ["offline-rule"],
        require_llm_runs=True,
        embedding_provider="hash",
        require_real_embedding=True,
        context_label="ragas",
    )
    assert v_offline.passed_guard is True
    assert v_offline.validity == VALIDITY_OFFLINE_SMOKE
    assert v_offline.run_label == RUN_LABEL_SMOKE

    # Even if real modes appear under --allow-offline-smoke, never mislabel as real_eval
    v_real = guard.evaluate(["real"], require_llm_runs=True, embedding_provider="openai", require_real_embedding=True)
    assert v_real.run_label == RUN_LABEL_SMOKE
    assert v_real.validity == VALIDITY_OFFLINE_SMOKE
