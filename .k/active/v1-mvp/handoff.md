# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`；本地 HEAD `d50d51c`；远端 `main` 已通过连接器同步到回调切片（含本 handoff）。
- 已完成：切片 1；2a schema+种子；2b 写网关 5 工具（submit_refund / create_approval_task / cancel_refund_reservation / update_shipping_address / create_after_sales_ticket）；2d 回调闭环：submit 提交并解锁后模拟支付渠道 XADD `stream:refund:callback` → 消费器幂等落终态（REFUNDED / PARTIAL_REFUNDED）+ 钱包入账 + 流水 attempts；异常重试指数退避到 `max-attempts` 后写 `refund_callback_dlq` 并 ACK；`@Scheduled` 500ms 轮询（`order-mcp.callback.scheduler-enabled=false` 可关）。

## 2. 工作区与卫生状态
- 工作区干净；`.env`（LLM_API_KEY、LLM_CHAT_MODEL=DeepSeek-Flash，已 gitignore）绝不提交；`.local-runtime/`、`target/` 已忽略。

## 3. 验证现状
- `mvn -B test`：BUILD SUCCESS；order-common 9/9 + order-mcp-server 28/28（BizSchema 7、SubmitRefund 7、ApprovalFlow 7、OrderOps 2、RefundCallbackFlow 5；真实 PG 16.4 + Redis 7.4.2）；`kmode scan --root . --compact` 通过（exit 0）。
- 沙箱工具链（repo 外 `/workspace/.tools`）：JDK 21.0.5、Maven 3.9.9（`/workspace/.tools/bin/mvn`，本地仓 `/workspace/.home/.m2/repository`）、PG 16.4 二进制（用户 `pguser`，数据 `.local-runtime/pgdata`）、Redis 7.4.2；本地 PG 5432（`order_agent`/`order_agent_test`，角色 `order_agent`）与 Redis 6379 已启动（新沙箱按 `.k/active/v1-mvp/ops.log` 重起）。
- LLM：新订阅 Key 实测 `/v1/models` 含 `DeepSeek-Flash`、`MiniMax-M4`；chat 探针 HTTP 200；尚未接 agent-app。

## 4. 未决点与阻塞
- 待推进：2c 读工具（get_order / list_user_orders / get_logistics / get_refund_status / evaluate_refund_policy 零写入）+ Streamable HTTP MCP 工具暴露 + REST `/api/refunds`（同网关）+ admin GET/reset + CORS；切片 3-6（混合 RAG / StateGraph+HITL / UI / eval）。

## 5. 下一窗首条动作
- `/k-save resume`；确认 PG/Redis 存活；随后写读工具与 `evaluate_refund_policy(evaluation_date)` 红测（按 order_date 选政策版本、零写入）并实现，再接 MCP 工具暴露与 REST。
