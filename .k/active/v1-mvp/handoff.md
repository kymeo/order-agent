# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`；本地 HEAD `a64dbde`；远端基线 `main@d9864ad`（本窗新提交已推后回填）。
- 已完成：切片 1；2a Flyway biz schema + 种子（3 店铺 × 20 订单、6 政策版本；ORD-A-012 已改 25000 分）；2b 写网关 5 个写工具：submit_refund / create_approval_task / cancel_refund_reservation / update_shipping_address / create_after_sales_ticket（服务端 operation_id → 账本去重 → Redisson 锁 → 独立 Bean 事务 → CAS + PolicyGuard + 审批校验/改额/回滚预占/重放）。

## 2. 工作区与卫生状态
- 工作区干净；`.env`（LLM_API_KEY、LLM_CHAT_MODEL=DeepSeek-Flash，已 gitignore）绝不提交；`.local-runtime/`、`target/` 已忽略。

## 3. 验证现状
- `mvn -B test`：BUILD SUCCESS；order-common 9/9 + order-mcp-server 23/23（BizSchema 7、SubmitRefund 7、ApprovalFlow 7、OrderOps 2；真实 PG 16.4 + Redis 7.4.2，含 50 并发重放=1 账本 1 流水 1 退款、0 残留锁）；`kmode scan --root . --compact` 通过。
- 沙箱工具链（repo 外 `/workspace/.tools`）：JDK 21.0.5、Maven 3.9.9（用 `/workspace/.tools/bin/mvn`，仓库 `/workspace/.home/.m2/repository`，阿里云镜像）、PG 16.4 二进制、Redis 7.4.2；本地 PG 127.0.0.1:5432（`order_agent`/`order_agent_test`，角色 `order_agent`）与 Redis 6379 已启动。
- LLM：新订阅 Key 实测 `/v1/models` 含 `DeepSeek-Flash`、`MiniMax-M4` 等，chat 探针 HTTP 200（尚未接 agent-app）。

## 4. 未决点与阻塞
- 待推进：2c 读工具 + Streamable HTTP MCP 暴露 + REST `/api/refunds` 与 admin GET/reset；2d 退款回调消费 + DLQ；切片 3-6（混合 RAG / StateGraph+HITL / UI / eval）。
- 已定口径：submit_refund 成功 = 订单 REFUND_PENDING、退款 PROCESSING、流水 PENDING；提交后由 mcp-server 模拟支付渠道向 Redis Stream `stream:refund:callback` 发回调，消费后落终态（REFUNDED/PARTIAL_REFUNDED）并入账钱包。

## 5. 下一窗首条动作
- `/k-save resume`；确认本地 PG/Redis 存活；随后写回调消费红测（成功→终态+钱包入账；重复回调不重复入账；坏消息退避重试→DLQ）并实现。
