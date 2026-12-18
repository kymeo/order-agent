"""Strict anti-fake-score guard rejecting offline-rule LLM / hash embeddings in real-eval mode."""

from __future__ import annotations

from collections.abc import Iterable

from .models import GuardVerdict

VALIDITY_REAL_VERIFIED = "REAL_VERIFIED"
VALIDITY_INVALID_OFFLINE = "INVALID_OFFLINE_FALLBACK"
VALIDITY_OFFLINE_SMOKE = "OFFLINE_SMOKE"

RUN_LABEL_REAL = "real_eval"
RUN_LABEL_INVALID = "invalid_offline_fallback"
RUN_LABEL_SMOKE = "offline_smoke"


def is_real_llm_mode(mode: str | None) -> bool:
    """Return True iff the reported llmMode strictly equals 'real'."""
    return mode is not None and mode.strip().lower() == "real"


def is_hash_embedding(provider: str | None) -> bool:
    """Return True if the embedding provider is missing, unknown, or an offline/hash fallback.

    Any real embedding provider (e.g. 'openai', 'openai:text-embedding-v4', 'minimax', 'minimax:embo-01')
    returns False and is accepted under --require-real-llm.
    """
    if provider is None:
        return True
    normalized = provider.strip().lower()
    if not normalized or normalized in {"unknown", "hash", "hashing", "offline", "none", "null"}:
        return True
    return normalized.startswith(("hash", "offline", "mock", "fake"))


class RealLlmGuard:
    """Enforces that real LLM / real embedding evaluations cannot be fabricated from offline fallbacks."""

    def __init__(self, *, require_real_llm: bool = True) -> None:
        self.require_real_llm = require_real_llm

    def evaluate(
        self,
        llm_modes: Iterable[str | None] = (),
        *,
        require_llm_runs: bool = False,
        embedding_provider: str | None = None,
        require_real_embedding: bool = False,
        context_label: str = "suite",
    ) -> GuardVerdict:
        observed: list[str] = []
        seen: set[str] = set()
        non_real: list[str] = []

        for raw in llm_modes:
            normalized = (raw or "").strip() or "missing"
            if normalized not in seen:
                seen.add(normalized)
                observed.append(normalized)
            if not is_real_llm_mode(raw) and normalized not in non_real:
                non_real.append(normalized)

        reasons: list[str] = []
        if require_llm_runs and not observed:
            reasons.append(f"{context_label}: no LLM runs observed while real LLM verification is required")
        if non_real:
            reasons.append(
                f"{context_label}: observed non-real llmMode={non_real} (strict mode requires llmMode=='real')"
            )
        if require_real_embedding and is_hash_embedding(embedding_provider):
            reasons.append(
                f"{context_label}: observed offline/hash embeddingProvider={embedding_provider!r} "
                "(strict mode requires a real embedding provider)"
            )

        if not self.require_real_llm:
            return GuardVerdict(
                validity=VALIDITY_OFFLINE_SMOKE,
                run_label=RUN_LABEL_SMOKE,
                passed_guard=True,
                llm_modes_observed=observed,
                embedding_provider=embedding_provider,
                invalid_reasons=reasons,
            )

        if reasons:
            return GuardVerdict(
                validity=VALIDITY_INVALID_OFFLINE,
                run_label=RUN_LABEL_INVALID,
                passed_guard=False,
                llm_modes_observed=observed,
                embedding_provider=embedding_provider,
                invalid_reasons=reasons,
            )

        return GuardVerdict(
            validity=VALIDITY_REAL_VERIFIED,
            run_label=RUN_LABEL_REAL,
            passed_guard=True,
            llm_modes_observed=observed,
            embedding_provider=embedding_provider,
            invalid_reasons=[],
        )
