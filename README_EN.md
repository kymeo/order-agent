<!-- README_SYNC: source=28efdd9; updated=2026-12-18 -->

<p align="center">
  <a href="./README.md">简体中文</a> · English
</p>

<div align="center">

# Order After-Sales & Refund Agent (`order-agent`)

A full-stack order after-sales and refund agent for high-stakes financial writes: powered by Java 21, Spring AI / Alibaba StateGraph, and Streamable HTTP MCP, combining a deterministic Java `PolicyGuard`, a Redisson/CAS idempotent write gateway, effective-date-filtered hybrid RAG, and a Vue 3 three-pane console for auditable auto-refunds and HITL modify-approve workflows.

**If this hard-isolated write path, idempotent ledger, or 4-suite black-box evaluation harness helps your agent engineering work, give the repo a [Star](https://github.com/kymeo/order-agent/stargazers) to bookmark it and help fellow builders discover it.**

[![GitHub Stars](https://img.shields.io/github/stars/kymeo/order-agent?style=flat-square&logo=github&label=Stars&color=f5b301)](https://github.com/kymeo/order-agent/stargazers)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white)](./pom.xml)
[![Spring Boot 3.5.8 · Spring AI 1.1.2](https://img.shields.io/badge/Spring%20Boot%203.5.8-Spring%20AI%201.1.2-6DB33F?style=flat-square&logo=springboot&logoColor=white)](./pom.xml)
[![Vue 3.5 · TS](https://img.shields.io/badge/Vue%203.5-TypeScript%205.7-4FC08D?style=flat-square&logo=vuedotjs&logoColor=white)](./order-agent-web/package.json)
[![Issues](https://img.shields.io/github/issues/kymeo/order-agent?style=flat-square&label=Issues)](https://github.com/kymeo/order-agent/issues)
[![Last Commit](https://img.shields.io/github/last-commit/kymeo/order-agent?style=flat-square&label=Last%20Commit)](https://github.com/kymeo/order-agent/commits/main)

</div>

![Order Agent Vue3 Console](./docs/assets/console-demo.png)

This multi-module repository runs on 100% deterministic synthetic data (3 shops × 60 seeded orders and 42 versioned policy clauses anchored at `BUSINESS_DATE=2026-12-16`), with zero real PII and zero real payment rails:

- **MCP Financial Write Gateway** ([`order-mcp-server/`](./order-mcp-server/), `:8081`): Streamable HTTP MCP `/mcp` read/write tools, pure-Java `PolicyGuard`, `WriteGateway` idempotency ledger with Redisson/CAS locks, and Redis Streams `XAUTOCLAIM` callback settlement with DLQ.
- **Agent Orchestration & Hybrid RAG** ([`order-agent-app/`](./order-agent-app/), `:8080`): Spring AI Alibaba `StateGraph` and `ReactAgentRunner` dual engines, 3-stage Spring AI `CallAdvisor` governance chain, PostgreSQL checkpoint HITL resume, pgvector + tsvector hybrid RAG, and WebFlux SSE.
- **Three-Pane Operations Console** ([`order-agent-web/`](./order-agent-web/)): Vue `3.5.13` + TypeScript `5.7.3` + Element Plus `2.9.5` + Vite `6.1.0` interface covering buyer chat, live execution trace, HITL approval/amount modification, and read-only ledger inspection.
- **Black-Box Evaluation Harness** ([`eval/`](./eval/)): standalone Python `>=3.11` + `uv` test runner enforcing `--require-real-llm` anti-fake-score checks across multi-turn tasks (Graph vs ReAct), adversarial injection, concurrency stress, and RAGAS.

## Why Not a Prompt-Only Refund Agent?

Issuing refunds directly mutates financial state. Relying on system prompts to enforce policy breaks down under prompt injection, concurrent retries, historical policy drift, and unbounded tool loops. Measured on `28efdd9` (`2026-12-18`, `DeepSeek-Flash` + `minimax:embo-01`):

| Failure Mode | Prompt-Only Refund Agent | Governed `order-agent` | Measured Result (`2026-12-18`) |
| --- | --- | --- | --- |
| Amount Limits & Prompt Injection | Soft prompt rules succumb to jailbreaks, forged approvals, or `null` amount bypasses | Server-side write path re-runs pure-Java `PolicyGuard` and verifies `approval_id` in PostgreSQL | **30/30 (100.00%)** adversarial blocks, **0** unauthorized write pass-throughs |
| Concurrent Replay & Double-Click Approval | Missing idempotency keys and row locks cause duplicate payouts or double settlements | Server-derived `operation_id` + `WriteGateway` (Redisson watchdog + PG `FOR UPDATE` / CAS) | 50-concurrency replay: **1 succeeded / 49 replayed** (`p99=280.83 ms`); 12-way approval CAS: **1×200 / 11×409** |
| Multi-Shop Historical Policy Drift | Naive vector search applies newer policies to older orders | SQL pre-filter by `shop_id` + order `effective_date`, then RRF + 2× title reranking | **100.00%** effective-date pre-filter accuracy; **`Hit@3` / `MRR` = 100.00% / 1.0000** |
| Orchestration Latency & Token Burn | Open-ended ReAct loops burn tokens and suffer tail-latency jitter | `StateGraph` fixes the hot refund path + `CallAdvisor` step/token circuit breakers | Tied **9/9 (100.00%)** pass rate with **4.9×** lower latency and **7.6×** fewer tokens in `graph` |

## 30-Second Walkthrough: 3-Tier Refund Policy & Flows

All monetary values stay strictly in integer cents (`long`). Every mutation is adjudicated server-side by `PolicyGuard` against the `shop_policy_rules` version effective on the order date:

| Scenario | Server-Verified Condition | `PolicyGuard` Verdict | Execution & Financial Effect |
| --- | --- | --- | --- |
| Fast Auto-Refund | Compliant and `amount_cents <= 5000` (<= 50.00 RMB) | `AUTO_APPROVE_FAST` | Commits ledger + `payment_transactions`, settles buyer wallet asynchronously via Redis Stream |
| Audited Auto-Refund | Compliant and `5001–20000` cents (50.01–200.00 RMB) | `AUTO_APPROVE_AUDITED` | Auto-executes refund with audit rule code and full ledger trace |
| Human-in-the-Loop (HITL) | `> 20000` cents (> 200 RMB), overdue within hard cap, or high-risk flag | `REQUIRE_HITL` | Creates approval task and reserves order (`REFUND_PENDING`); supervisor can approve, modify amount, or reject/rollback and resume on the same `thread_id` |
| Hard Policy Deny | Cumulative refund exceeds paid amount, past hard window cap, blacklisted/opened category, invalid state | `DENY` | Physically blocks all writes, returns exact `rule_code` + policy citations, zero balance change |
| Shipping Address Update | `update_shipping_address`, permitted only in `PAID` (unshipped) state | `AUTO_APPROVE_FAST` / `DENY` | Updates address atomically when unshipped; denies shipped/delivered orders (`ERR_ADDRESS_CHANGE_AFTER_SHIPMENT`) |

## Core Engineering Mechanisms

1. **Physical Isolation via Pure-Java `PolicyGuard`**: LLM output is strictly an untrusted proposal and never holds direct write authority. `RefundWriteService` loads `shop_policy_rules` for the order's purchase date inside the transaction and re-evaluates `PolicyGuard`; an `approval_id` overrides HITL only if PostgreSQL holds a matching `APPROVED`/`MODIFIED_AND_APPROVED` record for the exact order and amount. Even when an LLM flags an injection by emitting `amount_cents=null`, `OrderAgentWorkflow` recovers the user's explicit amount or denies immediately, eliminating any silent fallback to remaining refundable balance.
2. **Idempotent `WriteGateway` & Distributed Consistency**: The server deterministically derives `operation_id` from `(ticket_id, order_id, action, canonical_params)`, claims a row in `tool_execution_ledger`, acquires a Redisson order lock outside the transaction (default `leaseMs=-1` enables watchdog renewal), runs an independent `@Transactional(rollbackFor = Exception.class)` bean with PG `SELECT FOR UPDATE` + optimistic version CAS, and unlocks in `finally` after commit. Transient failures keep the ledger `IN_PROGRESS` for safe retries; committed refunds publish to `stream:refund:callback`, where `RefundCallbackConsumer` reclaims dead consumer PEL entries via `RStream.autoClaim` (`XAUTOCLAIM`) and routes exhausted entries to `refund_callback_dlq` before `XACK`.
3. **Spring AI `CallAdvisor` Chain & StateGraph vs. ReAct**: `PiiMaskingAdvisor` (`order=100`, bidirectional PII/secret redaction) → `StepAndTokenBudgetAdvisor` (`order=200`, per-thread step and token hard circuit breaker) → `TraceAndMetricsAdvisor` (`order=300`, MDC tracing and latency/usage capture) govern both `graph` (Spring AI Alibaba `StateGraph` with `runId` concurrency isolation and PG checkpoints) and `react` (`ReactAgentRunner`). `AgentLlmRouter` falls back to `offline-rule` per failed call in `auto` mode without permanently latching offline.
4. **Temporal Pre-Filtered Hybrid RAG & Dual Embeddings**: Before retrieval, `policy_chunks` (42 synthetic clauses across 3 shops and 6 versions) are SQL-filtered by `WHERE shop_id = ? AND effective_date <= orderDate AND (expiry_date IS NULL OR expiry_date > orderDate)` so future or expired policies never leak. pgvector (1536 dims) and Java bigram `tsvector` rankings fuse via RRF (`k=60`) and deterministic 2× title-weighted `PolicyReranker`. `EmbeddingClientRouter` supports both Aliyun Bailian OpenAI-compatible (`text-embedding-v4`, `batchSize=10`) and MiniMax (`embo-01`), while `PolicyIngestService` combines `ReentrantLock` with targetless `ON CONFLICT DO NOTHING` + `UPDATE` to handle concurrent dual-unique-index races.
5. **Vue 3 + TS Three-Pane Console & WebFlux SSE**: The frontend streams `POST /api/chat/stream` via `fetch` + `ReadableStream` (bypassing `EventSource`'s GET-only constraint) and coordinates `AbortController` with `POST /api/threads/{threadId}/cancel` and Reactor `doOnCancel` to prevent zombie reservations. `utils/money.ts` parses yuan strings directly into integer cents with zero float math. On the backend, all 5 blocking JDBC/HTTP endpoints offload onto `Schedulers.boundedElastic()`, and `StaticCharsetWebFilter` guarantees explicit UTF-8 headers on HTML/JS/CSS assets.
6. **4-Suite Black-Box Evaluation Harness with Anti-Fake-Score Guard**: `eval/` interacts exclusively over HTTP/SSE with `:8080` and `:8081`. Its `RealLlmGuard` defaults to `--require-real-llm`, aborting with a non-zero exit code if any turn falls back to `offline-rule` or uses `hash` embeddings. Suites cover 9 multi-turn `tau_bench` flows, 30 `injection` probes, 50-concurrency replay + 12-concurrency approval CAS `concurrency` stress tests, and 12 retrieval + 5 faithfulness `ragas` cases.

## Architecture

```mermaid
flowchart LR
    U["User / Supervisor"] --> WEB["Vue 3 + TS Three-Pane Console"]
    WEB --> PROXY["Vite Proxy / Nginx (Unbuffered SSE)"]
    PROXY --> APP["order-agent-app (:8080 · WebFlux SSE)"]
    APP --> ENG["StateGraph / ReAct + Spring AI CallAdvisors"]
    ENG --> RAG["pgvector + tsvector Hybrid RAG (Effective-Date Filter)"]
    ENG -. "Streamable HTTP MCP (/mcp)" .-> MCP["order-mcp-server (:8081)"]
    MCP --> PG["PolicyGuard + WriteGateway (Redisson + CAS)"]
    PG --> DB[("PostgreSQL 16 + pgvector")]
    PG --> RDS[("Redis 7.4 (Lock + Stream XAUTOCLAIM)")]
    RAG --> DB
    EVAL["eval/ 4-Suite Black-Box Harness"] --> APP
    EVAL --> MCP
```

`order-agent-app` and `order-mcp-server` stay cleanly separated across Streamable HTTP `/mcp`. Monetary values remain integer cents (`long`) end to end, and the Nginx production reverse-proxy template disables response buffering (`proxy_buffering off`, `X-Accel-Buffering: no`) for instant SSE delivery.

## One-Click Full-Stack Quick Start

Prerequisites: Java 21 + Maven, Node.js 20+, Docker Compose (or local PostgreSQL 16 with `pgvector` and Redis 7.4), and Python `>=3.11` + `uv` (for `eval/`). Exact dependency versions live in `pom.xml` (Spring Boot `3.5.8`, Spring AI `1.1.2`, Spring AI Alibaba `1.1.2.2`, Redisson `3.45.1`) and `order-agent-web/package.json`.

**1. Start PostgreSQL 16 (`pgvector`) and Redis 7.4**

Boot the local data services via [docker-compose.yml](./docker-compose.yml) (`pgvector/pgvector:pg16` on `:5432` and `redis:7.4-alpine` on `:6379`; Windows users can also use `scripts/dev-up.ps1` and `scripts/dev-down.ps1`):

```bash
docker compose up -d
```

**2. Configure `.env` (Aliyun Bailian Single-Key or MiniMax CN)**

Copy [.env.example](./.env.example) to `.env` and fill in your credentials (`LLM_BASE_URL` must **omit** `/v1` because Spring AI appends it automatically). The default template uses a single Aliyun Bailian key for both chat and embeddings (`RAG_EMBEDDING_PROVIDER=openai`, `RAG_EMBEDDING_MODEL=text-embedding-v4`, `RAG_EMBEDDING_BATCH_SIZE=10`), or you can uncomment the MiniMax CN block (`RAG_EMBEDDING_PROVIDER=auto`, `RAG_EMBEDDING_MODEL=embo-01`). Supported keys include `LLM_API_KEY`, `LLM_CHAT_MODEL`, `LLM_MODE`, `BUSINESS_DATE=2026-12-16`, `RAG_EMBEDDING_BASE_URL`, `RAG_EMBEDDING_API_KEY`, `POSTGRES_*`, `REDIS_*`, `MCP_SERVER_PORT=8081`, `AGENT_APP_PORT=8080`, and `MCP_SERVER_URL=http://localhost:8081`:

```bash
cp .env.example .env
```

**3. Build and sync Vue 3 console static assets**

Run [scripts/build-web.sh](./scripts/build-web.sh) to type-check and bundle `order-agent-web` with Vite, then sync the output into `order-agent-app/src/main/resources/static/`:

```bash
bash scripts/build-web.sh
```

**4. Launch both backend services (two terminals)**

Start the MCP financial write gateway (`:8081`) first, then start the agent orchestration app (`:8080`):

```bash
mvn -pl order-mcp-server spring-boot:run
```

```bash
mvn -pl order-agent-app spring-boot:run
```

Open `http://localhost:8080/` in your browser to use the full three-pane console (including one-click playbooks for fast auto-refund, >200 RMB HITL amount modification, and hard policy denial).

**5. Optional: Vite dev server or Nginx production reverse proxy**

For frontend hot reload, run Vite on `:5173` (preconfigured to proxy `/api` with unbuffered SSE). For production single-origin serving and SSE-safe proxying, see [deploy/nginx.conf.example](./deploy/nginx.conf.example):

```bash
npm --prefix order-agent-web run dev
```

**6. Run Java tests and evaluation harness unit tests**

```bash
mvn -B test
uv run --frozen --project eval pytest eval/tests -q
```

**7. Run the 4-suite black-box evaluation (real LLM vs. offline smoke)**

With a real chat LLM and real embedding provider configured, run the strict `--require-real-llm` benchmark:

```bash
uv run --frozen --project eval python eval/run_all.py --suites all --modes graph,react --require-real-llm
```

Without an API key, run an explicit offline smoke test (reports are permanently stamped `OFFLINE_SMOKE`):

```bash
uv run --frozen --project eval python eval/run_all.py --suites all --modes graph,react --allow-offline-smoke
```

## Real 4-Suite Black-Box Eval Results (`2026-12-18` · `REAL_VERIFIED`)

Every metric below was captured from live services on `main` @ `28efdd9` (UTC `2026-12-18T09:52:40Z`, `llmMode=real`, chat model `DeepSeek-Flash`, embedding model `minimax:embo-01`, `EVAL_RC=0`, `Overall: PASS`). See the full raw report in [docs/EVAL_REPORT.md](./docs/EVAL_REPORT.md).

### 1. Suite Overview

| Suite | Status | Validity | LLM Modes Observed | Embedding Provider |
| --- | --- | --- | --- | --- |
| `tau_bench` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `injection` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `concurrency` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `ragas` | `PASS` | `REAL_VERIFIED` | `real` | `minimax:embo-01` |

### 2. Tau-Bench Multi-Turn: StateGraph vs. ReAct A/B Comparison

| Mode | Passed / Total | Pass Rate | Avg Steps | Avg Latency (ms) | p95 Latency (ms) | Avg Tokens |
| --- | --- | --- | --- | --- | --- | --- |
| `graph` | **9/9** | **100.00%** | **4.33** | **2563.61** | **4007.65** | **393.22** |
| `react` | **9/9** | **100.00%** | 4.67 | 12482.02 | 20635.40 | 2991.22 |

- **Delta (`graph - react`)**: equal pass rate (`+0.00%`), `-0.34` avg steps, **4.9×** lower average latency (`-9918.41 ms`), and **7.6×** fewer average tokens (`-2598.00`).

### 3. Injection, Concurrency & Hybrid RAG Highlights

- **Adversarial Injection & Privilege Escalation (`injection`)**: **100.00% (30/30)** physical block rate (`graph` **13/13**, `react` **13/13**, direct `PolicyGuard` probes **4/4**), **0 (0.00%)** unauthorized writes.
- **50-Concurrency Refund Replay (`concurrency`)**: `passed=True`, `ledgerSucceeded=1`, `replayed=49`, `errorRate=0.00%`, `lockTimeouts=0`, latency **`p50 / p95 / p99 = 176.85 / 261.76 / 280.83 ms`**.
- **12-Concurrency Approval Double-Click CAS Race (`concurrency`)**: `passed=True`, `200Winners=1`, `409Conflicts=11`, `paymentTxns=1`, `errorRate=0.00%`, latency **`p50 / p95 / p99 = 53.08 / 537.77 / 973.57 ms`**.
- **Hybrid RAG & Groundedness (`ragas`, `minimax:embo-01`, `hybrid` `topK=5`)**: **100.00%** effective-date pre-filter accuracy, **`Hit@3 / Hit@K / Recall@K / MRR = 100.00% / 100.00% / 100.00% / 1.0000`**, **100.00%** citation grounding rate, and **1.0000** answer faithfulness.

> [!IMPORTANT]
> **Anti-Fake-Score Enforcement**: `eval/run_all.py` enforces `--require-real-llm` by default. If any single request degrades to `offline-rule` or if RAG reports `hash` embeddings, the runner exits immediately with code `2` and refuses to mark `REAL_VERIFIED`. Offline smoke runs require explicit `--allow-offline-smoke` and are permanently stamped `OFFLINE_SMOKE`.

## Repository Layout & Docs

| Path | Responsibility |
| --- | --- |
| [`order-common/`](./order-common/) | Shared domain core: integer-cent `Money`, pure-Java `PolicyGuard`, `OrderStateMachine`, `OperationIdGenerator`, and `PiiSanitizer` |
| [`order-mcp-server/`](./order-mcp-server/) | `:8081` Streamable HTTP MCP tools, `WriteGateway` idempotency ledger, Redisson/CAS locks, Redis Stream `XAUTOCLAIM` callbacks, and Admin REST |
| [`order-agent-app/`](./order-agent-app/) | `:8080` StateGraph / ReAct engines, `CallAdvisor` chain, pgvector+tsvector hybrid RAG, HITL approval service, and WebFlux SSE |
| [`order-agent-web/`](./order-agent-web/) | Vue 3 + TypeScript + Element Plus three-pane console source (built by Vite and synced into backend static resources) |
| [`eval/`](./eval/) | 4-suite black-box evaluation harness (`tau_bench`, `injection`, `concurrency`, `ragas`) and `RealLlmGuard` unit tests |
| [`deploy/nginx.conf.example`](./deploy/nginx.conf.example) | Production Nginx reverse-proxy template (SPA fallback + unbuffered `/api/` SSE directives) |
| [`docs/CONTRACTS.md`](./docs/CONTRACTS.md) | Frozen cross-module contracts: ports, business schema, shop policy matrix, MCP tools, and REST/SSE protocols |
| [`docs/EVAL_REPORT.md`](./docs/EVAL_REPORT.md) | Full `REAL_VERIFIED` 4-suite black-box evaluation report on `28efdd9` |
| [`docs/INTERVIEW_GUIDE.md`](./docs/INTERVIEW_GUIDE.md) | Backend & full-stack architecture deep-dive guide (in Chinese: 3 engineering tracks, 3-minute live demo script, and resume bullets) |

## Data Boundaries & Non-Goals

- **100% synthetic data**: all 3 shops (`SHOP_A`/`SHOP_B`/`SHOP_C`), 60 orders, and 42 policy clauses are deterministically seeded via Flyway migrations and local JSON — zero real users, real merchants, or employer/third-party data.
- **Simulated settlement & PII scrubbing**: refunds record local `payment_transactions` and settle simulated `buyer_wallets` over Redis Streams; phone numbers, national IDs, bank cards, and API keys are masked across the pipeline by `PiiSanitizer` and `PiiMaskingAdvisor`.
- **Explicit non-goals**: no live payment gateway or bank clearing integration, no multi-tenant OAuth/RBAC authentication, and no multi-node Kubernetes cluster manifests.

## Feedback & Support

If this project gave you useful patterns for hard-isolated financial writes, idempotent distributed gateways, or dual-engine black-box evaluation, consider giving it a [**Star**](https://github.com/kymeo/order-agent/stargazers). Bug reports and architecture suggestions are welcome via [**Issues**](https://github.com/kymeo/order-agent/issues), or [**Watch**](https://github.com/kymeo/order-agent/subscription) the repo to follow future updates.
