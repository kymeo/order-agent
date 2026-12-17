# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`；本地 HEAD `5738b5e`；远端 `main` 已通过连接器同步到 2c 切片。
- 已完成：切片 1；2a schema+种子；2b 写网关 5 工具；2d 回调闭环（提交+解锁后 XADD → 消费器幂等落终态 + 钱包入账 + 重试/DLQ）；2c 读工具 5 个（get_order / list_user_orders / get_logistics / get_refund_status / evaluate_refund_policy 零写入、按 order_date 选政策版本）+ 10 工具 Streamable HTTP MCP 暴露（snake_case）+ REST `/api/refunds`（同网关）+ `/api/admin/*` 7 个列表 + `/api/admin/demo/reset` + CORS。

## 2. 工作区与卫生状态
- 工作区干净；`.env`（LLM_API_KEY、LLM_CHAT_MODEL=DeepSeek-Flash，已 gitignore）绝不提交；`.local-runtime/`、`target/` 已忽略。

## 3. 验证现状
- `mvn -B test`：BUILD SUCCESS；order-common 9/9 + order-mcp-server 35/35（BizSchema 7、SubmitRefund 7、ApprovalFlow 7、OrderOps 2、RefundCallbackFlow 5、OrderReadTools 4、OrderRestController 3；真实 PG 16.4 + Redis 7.4.2）；`kmode scan --root . --compact` 通过（exit 0）。
- 沙箱工具链（repo 外 `/workspace/.tools`）：JDK 21.0.5、Maven 3.9.9（`/workspace/.tools/bin/mvn`，本地仓 `/workspace/.home/.m2/repository`）、PG 16.4 二进制（用户 `pguser`，数据 `.local-runtime/pgdata`）、Redis 7.4.2；PG 5432（`order_agent`/`order_agent_test`）与 Redis 6379 按 ops.log 重起（PG 可能被回收：先 status，若 defunct 删 `postmaster.pid` 与 `/tmp/.s.PGSQL.5432*` 再 start）。
- LLM：`LLM_API_KEY` 实测 `DeepSeek-Flash` 可用（HTTP 200）；尚未接 agent-app。

## 4. 未决点与阻塞
- 待推进：切片 3 混合 RAG（order-agent-app：pgvector+tsvector RRF+Rerank+Pre-filter+哈希增量）；切片 4 StateGraph/PG Checkpoint/HITL/SSE 取消/Advisors；切片 5 三栏 UI；切片 6 eval 4 组评测与 README/面试文档。

## 5. 下一窗首条动作
- `/k-save resume`；确认 PG/Redis 存活；随后读 `order-agent-app` 现有骨架与 `PolicyRetriever`，写混合 RAG（政策检索）红测并实现。
