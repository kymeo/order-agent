# 项目术语与不变量（Glossary）

| 术语 / 标识 | 真实含义 | 对应代码 / 契约 | 易错点 |
| :--- | :--- | :--- | :--- |
| `amount_cents` | 金额最小整数单位（人民币分，`long`） | `orders` / `refund_records` / `Money` | 严禁 `float`/`double`，输入校验 `> 0` 且不超可退余额 |
| `operation_id` | 写操作确定性幂等键 `sha256(ticket_id\|order_id\|action\|canonical_params)` | `OperationIdGenerator` / `tool_execution_ledger.operation_id` | 必须对参数键排序序列化，防重放与审批双击 |
| `OrderStatus` | 订单状态机 `PAID -> REFUND_PENDING -> REFUNDED`（含 `PARTIAL_REFUNDED`、`CLOSED`） | `OrderStateMachine` / `orders.status` | 须校验前置态，终态不可逆，禁绕过状态机直改库 |
| `Policy Guard` | 纯 Java 确定性售后规则硬校验网关（天数/限额/黑名单/累计额） | `PolicyGuard` | 严禁把硬规则只写进 Prompt；LLM 只能提结构化提案 |
| `effective_date` | 售后政策生效日期，按订单 `order_date` 前置过滤匹配历史生效版本 | `policy_chunks.effective_date` | 必须用下单日而非当前日期，禁止检索后再过滤 |
| `RRF` | pgvector 余弦向量与 PG `tsvector` 全文检索的倒数排名融合 | `HybridPolicyRetriever` | 融合后经 Rerank，返回强制附 `[clause_id + 原文切片]` |
| `HITL` | 人工审批挂起恢复（`> 200 元`、超期特批或高风险单持久化 PG Checkpoint） | `ApprovalService` / `graph_checkpoints` | 审批可改退款额，唤醒沿用原 `thread_id` 续跑 |
| `Streamable HTTP` | MCP 2025-03-26+ 协议传输，由 `order-mcp-server` 暴露 `/mcp` | `spring.ai.mcp.server.protocol=STREAMABLE` | 读写工具严格隔离，禁在事务内调 LLM HTTP |
| `DLQ` | 外部退款回调 Redis Stream 消费超退避上限后落库的死信表 | `refund_callback_dlq` | 回调幂等按 `operation_id` 去重，防重复入账 |
