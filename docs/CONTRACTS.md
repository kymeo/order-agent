# 模块间契约（v1-mvp，跨 Worker 唯一对齐源）

> 改本文件 = 改契约，须经协调者确认。金额一律 `*_cents`（`long`，人民币分），日期 `yyyy-MM-dd`，时间 ISO-8601 UTC。

## 1. 进程与端口
| 进程 | 端口 | 职责 |
| --- | --- | --- |
| `order-mcp-server` | 8081 | 业务库 Flyway（history 表 `flyway_history_biz`）、Streamable HTTP MCP `/mcp`、写网关、Redis Stream 回调、只读 Admin REST |
| `order-agent-app` | 8080 | StateGraph 编排、MCP Client、混合 RAG、Checkpoint、HITL、Advisors、SSE、静态三栏 UI；Flyway history 表 `flyway_history_agent` |
| PostgreSQL 16 + pgvector | 5432 | 单库 `order_agent`；测试库 `order_agent_test` |
| Redis | 6379 | Redisson 锁 `lock:order:{orderId}`、Stream `stream:refund:callback` |

## 2. 业务表（mcp-server 拥有，`db/migration/biz`）
- `orders(order_id PK, shop_id, user_id, item_name, category, paid_amount_cents CHECK>0, refunded_amount_cents DEFAULT 0 CHECK 0..paid, status, order_date, delivered_date, vip_member, high_risk_flag, opened_package, shipping_address, tracking_no, logistics_status, version, updated_at)`
- `refund_records(refund_id PK, operation_id UNIQUE, ticket_id, order_id, amount_cents CHECK>0, status RefundStatus, prev_order_status, rule_code, reason, approval_id NULL, approved_by, created_at, updated_at)`
- `tool_execution_ledger(operation_id PK, ticket_id, order_id, action, status IN_PROGRESS|SUCCEEDED|REJECTED|FAILED, request_json, response_json, created_at, updated_at)`
- `payment_transactions(txn_id PK, refund_id UNIQUE, operation_id UNIQUE, amount_cents, status PENDING|SUCCEEDED|FAILED, attempts, created_at, updated_at)` —— 真实"扣款流水"，压测断言 = 1
- `buyer_wallets(user_id PK, balance_cents >= 0, updated_at)` —— 回调成功后入账
- `after_sales_tickets(ticket_id PK, order_id, user_id, shop_id, type, status OPEN|WAITING_APPROVAL|RESOLVED|REJECTED|CANCELLED, summary, created_at, updated_at)`
- `approval_tasks(approval_id PK, thread_id, ticket_id, order_id, shop_id, requested_amount_cents, approved_amount_cents NULL, rule_code, reason, status ApprovalStatus, supervisor_id, supervisor_comment, created_at, decided_at)`
- `refund_callback_dlq(id PK, operation_id, payload_json, last_error, attempts, created_at)`
- 种子：3 店铺 × ≥ 20 订单（合成数据），覆盖 PAID/SHIPPED/DELIVERED、各类目、VIP、高风险、已拆封、超期；日期按业务日 `BUSINESS_DATE`（默认 `2026-12-16`）固定编写，评测可复现。
- `shop_policy_rules(shop_id, policy_version, effective_date, expiry_date NULL, standard_return_days, vip_return_days, hard_max_days, fast_auto_max_cents, audited_auto_max_cents, non_returnable_categories TEXT[], opened_non_returnable_categories TEXT[])`：Guard 按**下单日**取生效版本构造 `PolicyRuleConfig`（结构化规则入库，政策文本只负责解释与引用）。

### 店铺政策矩阵（trade 种子行 与 rag 政策原文必须一致）
| shop_id | 版本 | 生效区间 | 标准/VIP/硬上限天数 | 不可退类目 | 拆封不可退 |
| --- | --- | --- | --- | --- | --- |
| `SHOP_A` 服饰 | `A-2025` | 2025-01-01 ~ 2026-10-01 | 7 / 15 / 30 | CUSTOMIZED, INTIMATE_APPAREL | - |
| `SHOP_A` | `A-2026Q4` | 2026-10-01 ~ | 15 / 30 / 45 | CUSTOMIZED, INTIMATE_APPAREL | - |
| `SHOP_B` 数码 | `B-2025` | 2025-01-01 ~ 2026-07-01 | 7 / 15 / 30 | VIRTUAL_DIGITAL, CUSTOMIZED | - |
| `SHOP_B` | `B-2026H2` | 2026-07-01 ~ | 7 / 15 / 30 | VIRTUAL_DIGITAL, CUSTOMIZED, GIFT_CARD | SOFTWARE |
| `SHOP_C` 美妆生鲜 | `C-2025` | 2025-01-01 ~ 2026-09-01 | 7 / 15 / 30 | FRESH_FOOD | COSMETICS, PERSONAL_CARE |
| `SHOP_C` | `C-2026Q4` | 2026-09-01 ~ | 7 / 10 / 20 | FRESH_FOOD, INTIMATE_APPAREL | COSMETICS, PERSONAL_CARE |

金额阈值全店统一：`≤ 5000` 秒退、`5001–20000` 审计自动退、`> 20000` HITL。

## 3. MCP 工具（mcp-server `/mcp`，读写严格分组）
读：`get_order(order_id)`、`list_user_orders(user_id)`、`get_logistics(order_id)`、`get_refund_status(order_id)`、`evaluate_refund_policy(ticket_id, order_id, amount_cents, reason, evaluation_date?)`（服务端用库内订单字段跑 `PolicyGuard`，零写入）
写（全部：服务端自算 `operation_id` → 账本去重 → Redisson 锁 → 独立 Bean 事务 → 提交后解锁）：
- `submit_refund(ticket_id, order_id, amount_cents, reason, approval_id?)`：服务端强制再跑 `PolicyGuard`；`approval_id` 仅当库内审批单 `APPROVED/MODIFIED_AND_APPROVED` 且订单、金额一致才视为主管批准
- `create_approval_task(ticket_id, thread_id, order_id, amount_cents, rule_code, reason)`：原子写审批单 + 预占（订单 → `REFUND_PENDING`，退款单 `PENDING_APPROVAL`）
- `cancel_refund_reservation(ticket_id, order_id, approval_id)`：回滚预占（订单回 `prev_order_status`，退款单/审批单 `CANCELLED`）
- `update_shipping_address(ticket_id, order_id, new_address)`、`create_after_sales_ticket(ticket_id, order_id, user_id, type, summary)`
- 返回统一 JSON：`{ok, operation_id, decision, rule_code, message, data}`；重放返回首次结果且 `replayed=true`

## 4. mcp-server REST（同一网关代码路径，供压测/UI）
`POST /api/refunds`（同 `submit_refund` 入参）· `GET /api/admin/orders|refunds|ledger|transactions|wallets|approvals|dlq` · `POST /api/admin/demo/reset`（重置种子）· CORS 允许 `http://localhost:8080`

## 5. agent-app REST / SSE
- `POST /api/chat/stream` `{threadId?, ticketId?, userId, orderId?, message, mode: graph|react}` → `text/event-stream`，`data:` 为 `AgentStreamEvent`
- `GET /api/threads/{threadId}/events`（订阅续跑事件）· `POST /api/threads/{threadId}/cancel` · `GET /api/threads/{threadId}`
- `GET /api/approvals?status=PENDING` · `POST /api/approvals/{approvalId}/decision`（`ApprovalDecisionRequest`，`decision=APPROVE|MODIFY|REJECT`；CAS `WHERE status='PENDING'`，重复点击返回 409 + 首次结果）
- `POST /api/rag/search` `{query, shopId, orderDate, mode: vector|keyword|hybrid, topK}` → `PolicyCitationDto[]` · `POST /api/rag/ingest`
- `POST /api/agent/run`（非流式，评测用，入参同 chat）→ `{threadId, status, finalAnswer, events[], metrics}`
- `GET /api/config` → `{mcpAdminBaseUrl, llmMode: real|offline-rule, model}`

## 6. SSE 事件 `type`
`thread` · `node`(enter/exit) · `token` · `citation` · `tool_call`(name,args,operation_id) · `tool_result` · `guard`(PolicyGuardResult) · `interrupt`(approval_id) · `resumed` · `final` · `cancelled` · `error` · `metrics`(prompt/completion tokens, ttft_ms, latency_ms)

## 7. RAG（agent-app 拥有，`db/migration/agent/V1__rag.sql`）
`policy_chunks(chunk_id PK, clause_id, shop_id, policy_version, effective_date, expiry_date NULL, title, content, content_hash UNIQUE(shop_id,clause_id,policy_version), is_table, embedding vector(N), tsv tsvector)`；先 `WHERE shop_id=? AND effective_date<=orderDate AND (expiry_date IS NULL OR expiry_date>orderDate)` 预过滤再检索；中文分词用 Java 侧二元切分写入 `simple` 配置 tsvector；RRF k=60；回答必带 `[clause_id] 原文切片`。
Graph 侧接口：`PolicyRetriever.retrieve(query, shopId, orderDate, mode, topK) -> List<PolicyCitationDto>`。

## 8. LLM 模式
`LLM_API_KEY` 可用 → `llmMode=real`；不可用/429 → `offline-rule`（确定性规则抽取意图与提案），所有事件与评测报告必须带 `llmMode`；`offline-rule` 结果不得记为 LLM 指标。
