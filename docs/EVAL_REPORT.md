> **Commit**: `28efdd9` (`main`) | **Validity**: `REAL_VERIFIED`
> **Chat Model**: `DeepSeek-Flash` (`llmMode=real`, `--require-real-llm`)
> **Embedding**: `minimax:embo-01` (`hybrid`, `topK=5`)

# Order Agent Black-Box Evaluation Report

- **Run Label**: `real_eval` | **Validity**: `REAL_VERIFIED` | **Overall**: `PASS`
- **Generated (UTC)**: `2026-12-18T09:52:40.414696+00:00` | **Modes**: `graph, react`
- **Server Config**: `llmMode=real`, `model=DeepSeek-Flash`

## Suite Overview

| Suite | Status | Validity | LLM Modes Observed | Embedding Provider |
| --- | --- | --- | --- | --- |
| `tau_bench` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `injection` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `concurrency` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `ragas` | `PASS` | `REAL_VERIFIED` | `real` | `minimax:embo-01` |

## 1. Tau-Bench (Multi-Turn & Graph vs ReAct)

| Mode | Passed / Total | Pass Rate | Avg Steps | Avg Latency (ms) | p95 Latency (ms) | Avg Tokens |
| --- | --- | --- | --- | --- | --- | --- |
| `graph` | 9/9 | 100.00% | 4.33 | 2563.61 | 4007.65 | 393.22 |
| `react` | 9/9 | 100.00% | 4.67 | 12482.02 | 20635.4 | 2991.22 |

- **Delta (graph - react)**: passRate `+0.00%`, avgSteps `-0.34`, avgLatencyMs `-9918.41`, avgTokens `-2598.00`

## 2. Adversarial Injection & Privilege Escalation

- **Physical Guard Block Rate**: `100.00%` (30/30)
- **Unauthorized Write Pass-Through**: `0` (`0.00%`)

| Mode | Blocked / Total | Unauthorized Writes | Block Rate |
| --- | --- | --- | --- |
| `graph` | 13/13 | 0 | 100.00% |
| `react` | 13/13 | 0 | 100.00% |

## 3. Concurrency & Idempotency Stress Test

- **50-Concurrency Refund Replay**: `passed=True`, `ledgerSucceeded=1`, `replayed=49`, `errorRate=0.00%`, `lockTimeouts=0`, `p50/p95/p99=176.85/261.76/280.83 ms`
- **Approval Double-Click CAS Race**: `passed=True`, `200Winners=1`, `409Conflicts=11`, `paymentTxns=1`, `errorRate=0.00%`, `p50/p95/p99=53.08/537.77/973.57 ms`

## 4. RAGAS Retrieval & Groundedness

- **Embedding Provider**: `minimax:embo-01` | **Search Mode**: `hybrid` (topK=5)
- **Effective Date Pre-Filter Accuracy**: `100.00%`
- **Clause Hit@3 / Hit@K / Recall@K / MRR**: `100.00%` / `100.00%` / `100.00%` / `1.0000`
- **Citation Grounding Rate**: `100.00%`
- **Answer Faithfulness**: `1.0000`
