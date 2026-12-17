# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`；本地 HEAD `65952cc`；远端 `main` 已同步到 3a 切片（GitHub 仓库已公开，只经由连接器写入）。
- 已完成：切片 1；2a schema+种子；2b 写网关 5 工具；2d 回调闭环；2c 读工具 5 个 + 10 工具 MCP 暴露 + REST `/api/refunds`/`/api/admin/*`/`/api/admin/demo/reset` + CORS；3a 混合 RAG（agent Flyway `V1__rag.sql` pgvector 1536 维 + tsvector；42 条政策语料 6 版本×7 条；hash 增量 ingest；shop+orderDate 预过滤；keyword/vector/RRF k=60 + 确定性 rerank；MiniMax `embo-01` 真 embedding + offline hash 回退；`POST /api/rag/search|ingest`）。

## 2. 工作区与卫生状态
- 工作区干净；`.env`（LLM_API_KEY、LLM_CHAT_MODEL=DeepSeek-Flash，已 gitignore）绝不提交；已扫无密钥/绝对路径入库；`.local-runtime/`、`target/` 已忽略。
- 沙箱 PG 需 pgvector 0.8.0（已装入 `.tools/pg/pg16`，见 ops.log）；真实部署用 docker `pgvector/pgvector:pg16`。

## 3. 验证现状
- `mvn -B test`：BUILD SUCCESS；order-common 9/9 + order-mcp-server 35/35 + order-agent-app 11/11 = 55/55（真实 PG 16.4+pgvector、Redis 7.4.2、MiniMax embo-01 实测）；`kmode scan --root . --compact` 通过（exit 0）。
- 两模块 Flyway 均加 `baseline-version: 0`，修复共用测试库时非空 schema 跳过 V1 的坑。
- 工具链命令与 PG/Redis 重起步骤见前文/ops.log（PG 若 defunct：删 postmaster.pid 与 `/tmp/.s.PGSQL.5432*` 再 start）。

## 4. 未决点与阻塞
- 待推进：切片 4 StateGraph/PG Checkpoint/HITL/SSE 取消/Advisors + `/api/chat/stream` 等 REST；切片 5 三栏 UI；切片 6 eval 4 组评测与 README/面试文档。点评：需在切片 4 前确认 agent-app 的 MCP client 能连上 8081（当前测试禁用）。

## 5. 下一窗首条动作
- `/k-save resume`；确认 PG/Redis 存活；随后读 `PolicyRetriever`、`AgentStreamEvent`、`ApprovalDecisionRequest` 与 CONTRACTS §5/§6，写 StateGraph+HITL+SSE 红测。
