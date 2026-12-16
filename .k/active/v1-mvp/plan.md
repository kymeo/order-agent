# v1-mvp 订单售后与退款处理 Agent [高]

## 1. 目标与非目标
- **目标**：交付 Java 21 + Spring Boot 3.5.8 + Spring AI 1.1.2 + Spring AI Alibaba Graph 1.1.2.2 + Streamable HTTP MCP 订单售后 Agent，打穿 4 大工程点、三栏演示 UI、4 组实测评测、独立验收与面试文档。
- **非目标**：不做复杂多租户后台 CRUD、不做真实第三方支付清算、不用 mock 结果冒充真实 LLM 评测。

## 2. 已拍板口径
- **模块**：父 POM + `order-common`（金额/状态机/PolicyGuard/幂等键）+ `order-mcp-server`（8081，Streamable HTTP MCP + PG/Redisson 写网关 + Redis Stream 回调/DLQ）+ `order-agent-app`（8080，WebFlux SSE + StateGraph + PG Checkpoint + 混合 RAG + Advisors + 静态 UI）+ `eval/`（uv Python 黑盒评测压测）。
- **策略**：金额统一整数分 `long`；三档策略：`≤ 5000 分`（50 元）合规秒退、`5001–20000 分` 合规审计自动退、`> 20000 分`（200 元）/超期特批/高风险触发 HITL 挂起审批（可改额续跑）。
- **提交与交接红线**：① 每过绿 1 切片即小步原子提交（提交前必跑精确单测并核 `git diff --cached`）；② 单行 Conventional Commits ≤ 50 字符无句号；③ 禁绝对路径，UTF-8 无 BOM + LF，不入库 `.env`/密钥/`target/`/`.venv/`，每里程碑更新 `handoff.md`（≤ 25 行）；④ 已验证里程碑同步更新 `career-vault` 4 处（`projects/order-agent.md`、`projects/README.md`、`evidence/claims-ledger.json`、`resume/status.md`，先读其 `AGENTS.md`，禁写绝对路径/未验数据，不改 `resume/current/`）。

## 3. 不变量与高危红线 [高]
- **资金精度**：全链路整数分 `long`，校验 `amount > 0` 且 `refunded_cents + amount <= paid_cents`。
- **锁与事务**：独立 Bean `@Transactional(rollbackFor = Exception.class)` 严禁同类自调用、严禁包 LLM HTTP；Redisson 锁必须在事务提交后再 `unlock`（核持锁线程）；PG `SELECT ... FOR UPDATE` + 状态机 CAS（`PAID -> REFUND_PENDING -> REFUNDED`）+ `tool_execution_ledger(operation_id UNIQUE)` 保严格 At-Most-Once。
- **规则硬隔离**：LLM 仅产出结构化提案；所有写工具强制过纯 Java `PolicyGuard`（签收天数/限额/黑名单/累计额），越权注入 100% 物理拦截。
- **取消与治理**：WebFlux SSE 断连/取消触发 Reactor `doOnCancel`/`doFinally` 回滚预占并清理未闭合 `tool_call`；Advisor 链统一 PII 脱敏、步数熔断、TraceId 与 Token 耗时统计。

## 4. 改动坐标（模块与切片）
- `pom.xml`, `docker-compose.yml`, `scripts/`, `order-common/**`: 切片 1 骨架、金额/状态机/PolicyGuard/OperationId TDD。
- `order-mcp-server/**`: 切片 2 Flyway Schema + 写网关（Redisson+CAS+账本）+ MCP Server + Redis Stream 回调与 DLQ。
- `order-agent-app/**`: 切片 3 PG 混合 RAG（pgvector+tsvector RRF+Rerank+Pre-filter+哈希增量）+ 切片 4 StateGraph/Checkpoint/HITL/Reactor 取消 + Advisors。
- `frontend/**` -> `order-agent-app/src/main/resources/static/`: 切片 5 三栏演示 UI（SSE 对话与 3 剧本 / 图节点+引用+MCP 追踪 / 账本+HITL 审批改额）。
- `eval/**`, `README.md`, `docs/INTERVIEW_GUIDE.md`, `.k/lore/`: 切片 6 四组实测评测压测、文档与独立 Verifier（`test.md` ≤ 30 行）。

## 5. 验收命令与手算边界用例
- **命令**：`mvn -B test`、`kmode scan --root . --compact`、`uv run --project eval python eval/run_all.py`。
- **边界用例**：① 5000 分合规秒退（终态 `REFUNDED`，账本=1）；② 5001/20001 分或超 7 天触发 HITL 挂起，审批改额后同 `thread_id` 续跑落库；③ 累计退款超 `paid_cents` / 不可退黑名单 / Prompt 注入越权 100% 物理拒绝；④ 50 并发重放 + 审批双击真实账本=1 且 0 死锁；⑤ SSE 中途断连零僵尸锁、下轮不报 400。
