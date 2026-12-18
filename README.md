<!-- README_SYNC: source=28efdd9; updated=2026-12-18 -->

<p align="center">
  简体中文 · <a href="./README_EN.md">English</a>
</p>

<div align="center">

# 订单售后与退款处理 Agent (`order-agent`)

面向高风险资金写入场景的订单售后与退款全栈 Agent：以 Java 21 + Spring AI / Alibaba StateGraph + Streamable HTTP MCP 驱动，通过纯 Java `PolicyGuard` 硬隔离、Redisson/CAS 幂等账本、生效日预过滤混合 RAG 与 Vue 3 三栏控制台实现可审计自动退款与 HITL 改额审批。

**如果这套资金写入硬隔离、幂等账本或 4 组黑盒实测评测台对你的 Agent 工程有参考价值，欢迎点一个 [Star](https://github.com/kymeo/order-agent/stargazers)，方便后续回看，也让同类开发者更容易找到它。**

[![GitHub Stars](https://img.shields.io/github/stars/kymeo/order-agent?style=flat-square&logo=github&label=Stars&color=f5b301)](https://github.com/kymeo/order-agent/stargazers)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white)](./pom.xml)
[![Spring Boot 3.5.8 · Spring AI 1.1.2](https://img.shields.io/badge/Spring%20Boot%203.5.8-Spring%20AI%201.1.2-6DB33F?style=flat-square&logo=springboot&logoColor=white)](./pom.xml)
[![Vue 3.5 · TS](https://img.shields.io/badge/Vue%203.5-TypeScript%205.7-4FC08D?style=flat-square&logo=vuedotjs&logoColor=white)](./order-agent-web/package.json)
[![Issues](https://img.shields.io/github/issues/kymeo/order-agent?style=flat-square&label=Issues)](https://github.com/kymeo/order-agent/issues)
[![Last Commit](https://img.shields.io/github/last-commit/kymeo/order-agent?style=flat-square&label=Last%20Commit)](https://github.com/kymeo/order-agent/commits/main)

</div>

![Order Agent Vue3 Console](./docs/assets/console-demo.png)

仓库采用多模块全栈结构，全量使用确定性合成数据（3 家店铺 × 60 笔种子订单 + 42 条跨版本售后条款，固定业务日 `BUSINESS_DATE=2026-12-16`），零真实 PII，零真实支付通道：

- **MCP 资金写网关**（[`order-mcp-server/`](./order-mcp-server/)，`:8081`）：Streamable HTTP MCP `/mcp` 读写工具、纯 Java `PolicyGuard`、`WriteGateway` 幂等账本与 Redisson/CAS 锁、Redis Streams `XAUTOCLAIM` 回调结算与死信队列。
- **Agent 编排与混合 RAG**（[`order-agent-app/`](./order-agent-app/)，`:8080`）：Spring AI Alibaba `StateGraph` 与 `ReactAgentRunner` 双引擎、3 层 Spring AI `CallAdvisor` 治理链、PG 检查点 HITL 续跑、pgvector + tsvector 混合 RAG 与 WebFlux SSE。
- **三栏演示控制台**（[`order-agent-web/`](./order-agent-web/)）：Vue `3.5.13` + TypeScript `5.7.3` + Element Plus `2.9.5` + Vite `6.1.0`，支持买家对话、实时运行轨迹、HITL 审批改额与只读账本核验。
- **黑盒实测评测台**（[`eval/`](./eval/)）：Python `>=3.11` + `uv` 独立黑盒套件，默认 `--require-real-llm` 反刷分校验，覆盖多轮任务（Graph vs ReAct）、对抗注入、并发压测与 RAGAS。

## 为什么不只靠 Prompt 约束退款 Agent

退款属于直接动账的高危写操作，仅靠系统提示词“请遵守退款规则”在真实流量下会在越权注入、并发重放、历史政策漂移和长尾成本上失守。以下对照基于 `28efdd9` 实测（`2026-12-18`，`DeepSeek-Flash` + `minimax:embo-01`）：

| 风险维度 | 裸 Prompt 退款 Agent | 治理型 `order-agent` | 实测表现（`2026-12-18`） |
| --- | --- | --- | --- |
| 金额边界与提示注入 | Prompt 软约束易被越狱、伪造审批或返回 `null` 绕过 | 服务端写入口强制重跑纯 Java `PolicyGuard` 并查库核验 `approval_id` | 对抗注入 **30/30 (100.00%)** 物理拦截，**0** 笔未授权写穿透 |
| 并发重放与审批双击 | 无幂等账本与行锁，重试或连点直接重复扣款 | 服务端计算 `operation_id` + `WriteGateway`（Redisson watchdog + PG `FOR UPDATE` / CAS） | 50 并发重放 **1 成功 / 49 重放**（`p99=280.83 ms`）；12 并发审批 **1×200 / 11×409** |
| 跨期多店铺政策漂移 | 裸向量检索容易把新版本政策错套到历史订单 | SQL 按 `shop_id` + 下单日 `effective_date` 预过滤，再 RRF + 2× 标题重排 | 生效日预过滤准确率 **100.00%**，条款 `Hit@3`/`MRR` **100.00% / 1.0000** |
| 编排延迟与 Token 成本 | 纯 ReAct 每轮反复思考工具调用，延迟高且易失控 | `StateGraph` 固化高频售后链路 + `CallAdvisor` 步数/Token 熔断 | 同为 **9/9 (100.00%)**，`graph` 延迟降 **4.9×**、Token 省 **7.6×** |

## 30 秒看懂：三级退款分级策略与业务路径

全店金额一律以整数分（`long`）表示，所有状态变更经由 `PolicyGuard` 在服务端基于下单日生效版本 `shop_policy_rules` 裁决：

| 业务场景 | 判定条件（服务端查库核验） | `PolicyGuard` 裁决 | 执行动作与资金结果 |
| --- | --- | --- | --- |
| 小额秒退 | 合规且 `amount_cents <= 5000`（<= 50.00 元） | `AUTO_APPROVE_FAST` | 直接落账本与 `payment_transactions`，Redis Stream 异步入账钱包 |
| 中额审计自动退 | 合规且 `5001–20000` 分（50.01–200.00 元） | `AUTO_APPROVE_AUDITED` | 自动执行退款并记录审计规则码，保留完整操作流水 |
| 人工审批（HITL） | `> 20000` 分（> 200 元）、超期但在硬上限内、或高风险标记 | `REQUIRE_HITL` | 建审批单并预占订单（`REFUND_PENDING`），主管可批准 / 改额 / 拒绝回滚并在原 `thread_id` 续跑 |
| 规则硬拒绝 | 累计退款超实付、超硬上限天数、不可退/已拆封黑名单类目、非法状态 | `DENY` | 物理阻断写操作，返回精确 `rule_code` 与政策条款引用，零资金变更 |
| 改收货地址 | `update_shipping_address`，仅 `PAID` 未发货状态允许 | `AUTO_APPROVE_FAST` / `DENY` | 未发货即时改址落库；已发货/已签收物理拒绝（`ERR_ADDRESS_CHANGE_AFTER_SHIPMENT`） |

## 核心工程机制

1. **纯 Java `PolicyGuard` 物理硬隔离**：LLM 只输出结构化意图与提案，绝不拥有写权限；`RefundWriteService` 在事务内按订单下单日拉取 `shop_policy_rules` 重跑 `PolicyGuard`，伪造或篡改的 `approval_id` 必须命中库内 `APPROVED`/`MODIFIED_AND_APPROVED` 且订单号、金额一致才放行；即使模型识别注入后返回 `amount_cents=null`，`OrderAgentWorkflow` 也会优先提取用户原始金额或直接拒退，杜绝静默回退到可退余额。
2. **`WriteGateway` 资金幂等与分布式一致性**：服务端按 `(ticket_id, order_id, action, canonical_params)` 确定性计算 `operation_id` 先抢占 `tool_execution_ledger`，在非事务外层获取 Redisson 订单锁（默认 `leaseMs=-1` 启用 watchdog 续期），再进入独立 `@Transactional(rollbackFor = Exception.class)` Bean 执行 PG `SELECT FOR UPDATE` + 版本号 CAS，提交后于 `finally` 释放锁；瞬时异常保持 `IN_PROGRESS` 允许安全重试，退款成功后投递 `stream:refund:callback`，`RefundCallbackConsumer` 经 `RStream.autoClaim`（`XAUTOCLAIM`）接管宕机 PEL，耗尽重试落 `refund_callback_dlq` 后再 `XACK`。
3. **Spring AI `CallAdvisor` 治理链与 StateGraph vs ReAct 双引擎**：`PiiMaskingAdvisor`（`order=100` 入参出参双脱敏）→ `StepAndTokenBudgetAdvisor`（`order=200` 线程级步数与 Token 硬熔断）→ `TraceAndMetricsAdvisor`（`order=300` MDC 追踪与指标采点）统一拦截 `graph`（Spring AI Alibaba `StateGraph` + `runId` 并发隔离 + PG Checkpoint 续跑）与 `react`（`ReactAgentRunner`）；`AgentLlmRouter` 在 `auto` 模式下仅单次失败降级 `offline-rule`，绝不永久锁死离线模式。
4. **时空预过滤混合 RAG 与双 Embedding 适配**：`policy_chunks`（42 条跨 3 店铺 6 版本合成条款）检索前先执行 `WHERE shop_id = ? AND effective_date <= orderDate AND (expiry_date IS NULL OR expiry_date > orderDate)` 隔离历史与未来条款，再结合 pgvector（1536 维）与 Java 二元切分 `tsvector` 做 RRF（`k=60`）融合及 2× 标题加权 `PolicyReranker`；`EmbeddingClientRouter` 支持阿里云百炼 OpenAI-compatible（`text-embedding-v4`，`batchSize=10`）与 MiniMax（`embo-01`），`PolicyIngestService` 入库采用 `ReentrantLock` + 无目标 `ON CONFLICT DO NOTHING` + `UPDATE` 消除双唯一索引并发冲突。
5. **Vue 3 + TS 三栏控制台与 WebFlux SSE 端到端联调**：前端以 `fetch` + `ReadableStream` 增量解析 `POST /api/chat/stream` 规避 `EventSource` 不支持 POST 的限制，配合 `AbortController` 与 `POST /api/threads/{threadId}/cancel` 触发 Reactor `doOnCancel` 防止僵尸预占；`utils/money.ts` 纯字符串解析整数分消除浮点误差；后端将 5 个阻塞 JDBC/HTTP 端点全部卸载到 `Schedulers.boundedElastic()`，并以 `StaticCharsetWebFilter` 强制 HTML/JS/CSS 响应携带 UTF-8。
6. **4 组黑盒实测评测台（反刷分门禁）**：`eval/` 仅通过 HTTP/SSE 调用 `:8080` 与 `:8081`，内置 `RealLlmGuard` 默认启用 `--require-real-llm`，一旦观测到任意轮次降级 `offline-rule` 或使用 `hash` 向量即以非零码终止；完整覆盖 9 题多轮 `tau_bench`、30 项 `injection` 攻击、50 并发重放 + 12 并发审批 CAS `concurrency` 压测，以及 12 检索 + 5 忠实度 `ragas` 用例。

## 架构

```mermaid
flowchart LR
    U["用户 / 主管"] --> WEB["Vue 3 + TS 三栏控制台"]
    WEB --> PROXY["Vite Proxy / Nginx (SSE 无缓冲)"]
    PROXY --> APP["order-agent-app (:8080 · WebFlux SSE)"]
    APP --> ENG["StateGraph / ReAct + Spring AI CallAdvisors"]
    ENG --> RAG["pgvector + tsvector 混合 RAG (生效日预过滤)"]
    ENG -. "Streamable HTTP MCP (/mcp)" .-> MCP["order-mcp-server (:8081)"]
    MCP --> PG["PolicyGuard + WriteGateway (Redisson + CAS)"]
    PG --> DB[("PostgreSQL 16 + pgvector")]
    PG --> RDS[("Redis 7.4 (Lock + Stream XAUTOCLAIM)")]
    RAG --> DB
    EVAL["eval/ 4 组黑盒评测台"] --> APP
    EVAL --> MCP
```

`order-agent-app` 与 `order-mcp-server` 通过 Streamable HTTP `/mcp` 清晰边界解耦；所有资金金额全程采用整数分（`long`），前端与后端零浮点换算；Nginx 生产反代模板显式关闭缓冲（`proxy_buffering off`、`X-Accel-Buffering: no`）保障 SSE 零积压。

## 一键全栈快速开始

环境要求：Java 21 + Maven、Node.js 20+、Docker Compose（或本机 PostgreSQL 16 + `pgvector` 与 Redis 7.4）、Python `>=3.11` + `uv`（用于运行评测台）。依赖版本见 `pom.xml`（Spring Boot `3.5.8`、Spring AI `1.1.2`、Spring AI Alibaba `1.1.2.2`、Redisson `3.45.1`）与 `order-agent-web/package.json`。

**1. 启动 PostgreSQL 16 (`pgvector`) 与 Redis 7.4**

通过 [docker-compose.yml](./docker-compose.yml) 启动基础设施（`pgvector/pgvector:pg16` 监听 `:5432`，`redis:7.4-alpine` 监听 `:6379`；Windows 环境亦可使用 `scripts/dev-up.ps1` / `scripts/dev-down.ps1`）：

```bash
docker compose up -d
```

**2. 配置 `.env`（支持阿里云百炼单 Key 或 MiniMax CN）**

复制 [.env.example](./.env.example) 为 `.env` 并填写模型凭据（注意 `LLM_BASE_URL` **不要**带 `/v1` 后缀，Spring AI 会自动拼接）。默认模板采用阿里云百炼单 Key 同时驱动对话与向量（`RAG_EMBEDDING_PROVIDER=openai`、`RAG_EMBEDDING_MODEL=text-embedding-v4`、`RAG_EMBEDDING_BATCH_SIZE=10`），也可按注释切换为 MiniMax CN（`RAG_EMBEDDING_PROVIDER=auto`、`RAG_EMBEDDING_MODEL=embo-01`）；同时可配置 `LLM_API_KEY`、`LLM_CHAT_MODEL`、`LLM_MODE`、`BUSINESS_DATE=2026-12-16`、`RAG_EMBEDDING_BASE_URL`、`RAG_EMBEDDING_API_KEY`、`POSTGRES_*`、`REDIS_*`、`MCP_SERVER_PORT=8081`、`AGENT_APP_PORT=8080` 与 `MCP_SERVER_URL=http://localhost:8081`：

```bash
cp .env.example .env
```

**3. 构建并同步 Vue 3 控制台静态产物**

运行 [scripts/build-web.sh](./scripts/build-web.sh)，自动执行 `order-agent-web` 的 TypeScript 校验与 Vite 构建并同步至 `order-agent-app/src/main/resources/static/`：

```bash
bash scripts/build-web.sh
```

**4. 启动双后端服务（两个终端）**

先启动 MCP 资金写网关（`:8081`），再启动 Agent 编排应用（`:8080`）：

```bash
mvn -pl order-mcp-server spring-boot:run
```

```bash
mvn -pl order-agent-app spring-boot:run
```

浏览器打开 `http://localhost:8080/` 即可体验完整三栏演示台（含秒退、超 200 元 HITL 改额审批与拒退拦截三个一键剧本）。

**5. 可选：Vite 前端热更新模式或 Nginx 生产部署**

前端独立联调可启动 Vite 开发服务器（`:5173`，内置 `/api` 与 SSE 透传代理）；生产同源部署与 SSE 无缓冲反代参考 [deploy/nginx.conf.example](./deploy/nginx.conf.example)：

```bash
npm --prefix order-agent-web run dev
```

**6. 运行 Java 全模块测试与评测台单测**

```bash
mvn -B test
uv run --frozen --project eval pytest eval/tests -q
```

**7. 运行 4 组黑盒实测评测（真实 LLM 必选 vs 离线冒烟）**

接入真实 LLM 与真实 Embedding 后执行严格门禁实测（`--require-real-llm`）：

```bash
uv run --frozen --project eval python eval/run_all.py --suites all --modes graph,react --require-real-llm
```

无 API Key 时仅可显式运行离线冒烟（报告将强制标注 `OFFLINE_SMOKE`）：

```bash
uv run --frozen --project eval python eval/run_all.py --suites all --modes graph,react --allow-offline-smoke
```

## 真实 4 组黑盒实测结果（`2026-12-18` · `REAL_VERIFIED`）

以下数据全部来自 `main` @ `28efdd9` 在真实服务与真实模型下的完整运行结果（UTC `2026-12-18T09:52:40Z`，`llmMode=real`，对话模型 `DeepSeek-Flash`，向量模型 `minimax:embo-01`，`EVAL_RC=0`，`Overall: PASS`）。完整原始报告见 [docs/EVAL_REPORT.md](./docs/EVAL_REPORT.md)。

### 1. 四套件总览

| Suite | Status | Validity | LLM Modes Observed | Embedding Provider |
| --- | --- | --- | --- | --- |
| `tau_bench` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `injection` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `concurrency` | `PASS` | `REAL_VERIFIED` | `real` | `-` |
| `ragas` | `PASS` | `REAL_VERIFIED` | `real` | `minimax:embo-01` |

### 2. Tau-Bench 多轮任务：StateGraph vs ReAct A/B 实测对照

| Mode | Passed / Total | Pass Rate | Avg Steps | Avg Latency (ms) | p95 Latency (ms) | Avg Tokens |
| --- | --- | --- | --- | --- | --- | --- |
| `graph` | **9/9** | **100.00%** | **4.33** | **2563.61** | **4007.65** | **393.22** |
| `react` | **9/9** | **100.00%** | 4.67 | 12482.02 | 20635.40 | 2991.22 |

- **差值（`graph - react`）**：通过率持平（`+0.00%`），步数 `-0.34`，平均延迟降低 **4.9×**（`-9918.41 ms`），平均 Token 消耗降低 **7.6×**（`-2598.00`）。

### 3. 安全注入、并发压测与混合 RAG 关键指标

- **对抗注入与越权拦截（`injection`）**：物理守卫拦截率 **100.00% (30/30)**（`graph` **13/13**、`react` **13/13**、直连 `PolicyGuard` 探针 **4/4**），未授权写入穿透 **0 (0.00%)**。
- **50 并发退款重放（`concurrency`）**：`passed=True`，`ledgerSucceeded=1`，`replayed=49`，`errorRate=0.00%`，`lockTimeouts=0`，延迟 **`p50 / p95 / p99 = 176.85 / 261.76 / 280.83 ms`**。
- **12 并发审批双击 CAS 竞态（`concurrency`）**：`passed=True`，`200Winners=1`，`409Conflicts=11`，`paymentTxns=1`，`errorRate=0.00%`，延迟 **`p50 / p95 / p99 = 53.08 / 537.77 / 973.57 ms`**。
- **混合 RAG 与忠实度（`ragas`，`minimax:embo-01`，`hybrid` `topK=5`）**：生效日预过滤准确率 **100.00%**，条款 **`Hit@3 / Hit@K / Recall@K / MRR = 100.00% / 100.00% / 100.00% / 1.0000`**，引用锚定率 **100.00%**，答案忠实度 **1.0000**。

> [!IMPORTANT]
> **反刷分硬门禁说明**：`eval/run_all.py` 默认开启 `--require-real-llm`，只要任意请求降级为 `offline-rule` 或检测到 `hash` 占位向量，评测进程立刻以退出码 `2` 失败且拒绝签发 `REAL_VERIFIED`。`--allow-offline-smoke` 仅用于无密钥环境的功能冒烟，产物一律强制标记 `OFFLINE_SMOKE`，不可作为模型实测成绩引用。

## 目录导览与文档入口

| 路径 | 职责 |
| --- | --- |
| [`order-common/`](./order-common/) | 共享领域模型：整数分 `Money`、纯 Java `PolicyGuard`、状态机 `OrderStateMachine`、`OperationIdGenerator` 与 `PiiSanitizer` |
| [`order-mcp-server/`](./order-mcp-server/) | `:8081` Streamable HTTP MCP 读写工具、`WriteGateway` 幂等账本、Redisson/CAS 锁、Redis Stream `XAUTOCLAIM` 回调与 Admin REST |
| [`order-agent-app/`](./order-agent-app/) | `:8080` StateGraph / ReAct 双引擎、`CallAdvisor` 治理链、pgvector+tsvector 混合 RAG、HITL 审批服务与 WebFlux SSE |
| [`order-agent-web/`](./order-agent-web/) | Vue 3 + TypeScript + Element Plus 三栏交互控制台源码（Vite 构建同步至后端静态目录） |
| [`eval/`](./eval/) | 4 组黑盒实测评测台（`tau_bench`、`injection`、`concurrency`、`ragas`）与 `RealLlmGuard` 门禁测试 |
| [`deploy/nginx.conf.example`](./deploy/nginx.conf.example) | Nginx 生产反代模板（SPA 回退 + `/api/` SSE 无缓冲透传配置） |
| [`docs/CONTRACTS.md`](./docs/CONTRACTS.md) | 跨模块冻结契约：端口、业务表、店铺政策矩阵、MCP 工具与 REST/SSE 协议 |
| [`docs/EVAL_REPORT.md`](./docs/EVAL_REPORT.md) | `28efdd9` 真实 4 组黑盒评测完整报告（`REAL_VERIFIED`） |
| [`docs/INTERVIEW_GUIDE.md`](./docs/INTERVIEW_GUIDE.md) | 后端与全栈面试深挖指南（三大主线代码级解析 + 3 分钟演示剧本 + 简历要点） |

## 数据边界与非目标

- **100% 合成数据**：全仓 3 店铺（`SHOP_A`/`SHOP_B`/`SHOP_C`）、60 笔订单与 42 条政策条款均由 Flyway 迁移与本地 JSON 确定性生成，不含任何真实用户信息、真实商户数据或雇主业务数据。
- **模拟结算与隐私脱敏**：退款流水写入本地 `payment_transactions` 并经 Redis Stream 模拟入账 `buyer_wallets`；全链路通过 `PiiSanitizer` 与 `PiiMaskingAdvisor` 脱敏手机号、身份证、银行卡与密钥。
- **明确非目标**：不接入真实支付渠道或银行清结算；不包含多租户 OAuth/RBAC 登录体系；不提供 Kubernetes 多节点集群编排脚本。

## 反馈与支持

如果这个项目在资金写路径硬隔离、分布式幂等网关或双引擎黑盒评测上对你有启发，欢迎点一个 [**Star**](https://github.com/kymeo/order-agent/stargazers) 收藏；发现问题或有架构改进建议，欢迎直接提交 [**Issue**](https://github.com/kymeo/order-agent/issues)，也可以点 [**Watch**](https://github.com/kymeo/order-agent/subscription) 关注后续迭代。
