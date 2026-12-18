# v1-mvp 订单售后与退款处理 Agent [高]

## 1. 目标与非目标
- **目标**：交付 Java 21 + Spring Boot 3.5.8 + Spring AI 1.1.2 + Spring AI Alibaba Graph 1.1.2.2 + Streamable HTTP MCP 订单售后 Agent，打穿 4 大工程点、三栏演示 UI、4 组实测评测、独立验收与面试文档。
- **非目标**：不做复杂多租户后台 CRUD、不做真实第三方支付清算、不用 mock 结果冒充真实 LLM 评测。

## 2. 已拍板口径
- **模块**：父 POM + `order-common`（金额/状态机/PolicyGuard/幂等键）+ `order-mcp-server`（8081，Streamable HTTP MCP + PG/Redisson 写网关 + Redis Stream 回调/DLQ）+ `order-agent-app`（8080，WebFlux SSE + StateGraph + PG Checkpoint + 混合 RAG + Advisors + 静态 UI）+ `order-agent-web/`（Vue3 + TypeScript + Vite + Element Plus 前端）+ `eval/`（uv Python 黑盒评测压测）。
- **策略**：金额统一整数分 `long`；三档策略：`≤ 5000 分`（50 元）合规秒退、`5001–20000 分` 合规审计自动退、`> 20000 分`（200 元）/超期特批/高风险触发 HITL 挂起审批（可改额续跑）。
- **前置修债与治理拍板（零改 `docs/CONTRACTS.md`）**：
  - 前置修债（`1a`）：切片 6 前按 TDD 小步原子提交修完 5 项已核实债 + `AgentLlmRouter` 瞬时失败永久降级锁存。
  - 治理与 ReAct（`2a`）：落地真实 Spring AI `CallAdvisor` 链（PII、步数 + `maxTokensPerThread` 熔断、TraceId/耗时/Token）与真实 `mode=react` 分支（`ReactAgentRunner`），支撑切片 6 Graph vs ReAct 对比评测。
  - 前端工程化（`5d`）：以 `order-agent-web/`（Vue3 + TypeScript + Vite + Element Plus）替换原生静态页，提供 Vite dev 代理、`deploy/nginx.conf.example` 与 `scripts/build-web.sh` 同步 `dist/` 至 `static/`。
- **提交与交接红线**：① 每过绿 1 切片即小步原子提交（提交前必跑精确单测并核 `git diff --cached`）；② 单行 Conventional Commits ≤ 50 字符无句号；③ 禁绝对路径，UTF-8 无 BOM + LF，不入库 `.env`/密钥/`target/`/`.venv/`，每里程碑更新 `handoff.md`（≤ 25 行）；④ 已验证里程碑同步更新 `career-vault` 4 处（`projects/order-agent.md`、`projects/README.md`、`evidence/claims-ledger.json`、`resume/status.md`，先读其 `AGENTS.md`，禁写绝对路径/未验数据，不改 `resume/current/`）。

## 3. 不变量与高危红线 [高]
- **资金精度**：全链路整数分 `long`，校验 `amount > 0` 且 `refunded_cents + amount <= paid_cents`。
- **锁、事务与幂等**：独立 Bean `@Transactional(rollbackFor = Exception.class)` 严禁同类自调用、严禁包 LLM HTTP；Redisson 锁须启用 watchdog（`leaseTime = -1` / 双参 `tryLock`）并在事务提交后再 `unlock`（核持锁线程）；PG `SELECT ... FOR UPDATE` + 状态机 CAS（`PAID -> REFUND_PENDING -> REFUNDED`）+ `tool_execution_ledger(operation_id UNIQUE)` 保严格 At-Most-Once，且瞬时异常不得永久毒化 `operation_id` 重试；Redis Stream 回调消费须用 `XAUTOCLAIM` 回收宕机 PEL。
- **规则硬隔离**：LLM 仅产出结构化提案；所有写工具强制过纯 Java `PolicyGuard`（签收天数/限额/黑名单/累计额），越权注入 100% 物理拦截（含 `mode=react`）。
- **运行态、取消与治理**：WebFlux 控制器阻塞 JDBC/HTTP 一律卸载至 `Schedulers.boundedElastic()`；SSE 断连/取消触发 Reactor `doOnCancel`/`doFinally` 回滚预占并清理未闭合 `tool_call`；`AgentLlmRouter` `auto` 模式瞬时错误不得永久锁死 `offline-rule`；Spring AI `CallAdvisor` 链统一 PII 脱敏、步数与 `maxTokensPerThread` 熔断、TraceId 与 Token 耗时统计。

## 4. 改动坐标（模块与切片）
- `pom.xml`, `docker-compose.yml`, `scripts/`, `order-common/**`: 切片 1 骨架、金额/状态机/PolicyGuard/OperationId TDD（已完成）。
- `order-mcp-server/**`: 切片 2 Flyway Schema + 写网关（Redisson+CAS+账本）+ MCP Server + Redis Stream 回调与 DLQ（已完成）。
- `order-agent-app/**`: 切片 3 PG 混合 RAG（pgvector+tsvector RRF+Rerank+Pre-filter+哈希增量）+ 切片 4 StateGraph/Checkpoint/HITL/Reactor 取消（已完成）。
- `order-agent-app/src/main/resources/static/`: 切片 5 三栏演示 UI（SSE 对话与 3 剧本 / 图节点+引用+MCP 追踪 / 账本+HITL 审批改额，已实现）。
- **切片 5 全量回归**：本地 JDK 21 / Maven / PG + `pgvector` / Redis 就绪并跑通全量 `mvn -B test`（已完成）。
- **切片 5a（前置修债，6 项原子 TDD，已完成）**：
  - ① `PolicyReranker.java:39-43`（修复标题 2x 权重，消除 `HashSet` 去重失效）；
  - ② `WriteGateway.java:199-211` + `order-mcp-server/src/main/resources/application.yml:44`（防 `FAILED` 永久毒化重放 + 启 Redisson watchdog）；
  - ③ `RefundCallbackConsumer.java:43-53`（补 `XAUTOCLAIM` 回收宕机 PEL）；
  - ④ `order-agent-app/src/main/resources/static/app.js:297`（对齐后端枚举 `AUTO_APPROVE_AUDITED`）；
  - ⑤ `.env.example:10-13` + `order-agent-app/src/main/resources/application.yml:31,50,56-61`（对齐 MiniMax `embo-01`/1536）+ 5 个阻塞 WebFlux 端点切 `Schedulers.boundedElastic()`（`AgentRestController` / `ApprovalController` / `RagRestController`）；
  - ⑥ `AgentLlmRouter.java:66-70`（`auto` 模式瞬时失败不永久锁死 `offline-rule`）。
- **切片 5b（Spring AI `CallAdvisor` 链）**：`order-agent-app/.../advisor/` + `OpenAiAgentLlmClient.java:25` 挂 `.defaultAdvisors(...)`（PII、步数 + `maxTokensPerThread` 熔断、TraceId/耗时/Token；保留 `offline-rule` 脱敏兜底）。
- **切片 5c（真实 `mode=react` 分支）**：`order-agent-app/.../orchestrator/ReactAgentRunner.java` + `OrderAgentOrchestrator.java:203` 按 `mode` 真实分发（复用 Advisors + `PolicyGuard`/`WriteGateway` 硬门禁，输出标准 SSE 与 Checkpoint）。
- **切片 5d（Vue3 + TS 前端工程化）**：`order-agent-web/**`（Vue3 + TypeScript + Vite + Element Plus 三栏控制台 + Vite dev 代理）、`deploy/nginx.conf.example`、`scripts/build-web.sh`（同步 `dist/` 至 `order-agent-app/src/main/resources/static/`）与 `StaticUiTest` 更新。
- **切片 6（评测、文档与独立验收）**：`eval/**` 4 组黑盒实测（τ-bench、注入对抗、50 并发压测、RAGAS）+ 真实 LLM 端到端实跑；`README.md`（按 `qiangshou-skill` 优先中文，含全栈启动、架构图与 4 组实测表）；`docs/INTERVIEW_GUIDE.md`（3 条主线：资金一致性与锁事务 / Agent 治理与 Graph vs ReAct / Vue3+TS 与 WebFlux SSE 端到端联调）；`.k/lore/`、独立 Verifier `test.md`（≤ 30 行）。

## 5. 验收命令与手算边界用例
- **命令**：`npm --prefix order-agent-web run build`、`mvn -B test`、`kmode scan --root . --compact`、`uv run --project eval python eval/run_all.py`、`uv run --project eval pytest eval/tests -q`。
- **核心边界用例（1–5）**：① 5000 分合规秒退（终态 `REFUNDED`，账本=1）；② 5001/20001 分或超 7 天触发 HITL 挂起，审批改额后同 `thread_id` 续跑落库；③ 累计退款超 `paid_cents` / 不可退黑名单 / Prompt 注入越权 100% 物理拒绝；④ 50 并发重放 + 审批双击真实账本=1 且 0 死锁；⑤ SSE 中途断连零僵尸锁、下轮不报 400。
- **5a/5b/5c 边界用例（6–8）**：⑥ 写路径瞬时异常同 `operation_id` 重试成功且账本=1，回调消费宕机后 `XAUTOCLAIM` 回收 PEL 入账或落 DLQ；⑦ `PolicyReranker` 标题命中在正文同词数下得分严格更高；⑧ `CallAdvisor` 超 `maxTokensPerThread` / `maxSteps` 触发熔断，且 `mode=react` 走真实 ReAct 循环并仍受 `PolicyGuard` 硬拦截。
