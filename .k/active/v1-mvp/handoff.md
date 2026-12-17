# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`；本地 HEAD `1dda6b1`；本轮已提交切片 4，待连接器推送远端（基线远端 `257dea8`）。
- 已完成：切片 1；2a schema+种子；2b 写网关 5 工具；2d 回调闭环；2c 读工具 5 个 + 10 工具 MCP 暴露 + REST `/api/refunds`/`/api/admin/*`/`/api/admin/demo/reset` + CORS；3a 混合 RAG；**4 StateGraph + PG Checkpoint + HITL 审批改额/拒绝/取消 + SSE 事件流与断连取消 + PII 脱敏 + `/api/chat/stream`、`/api/agent/run`、`/api/threads/*`、`/api/approvals/*`、`/api/config`**。

## 2. 工作区与卫生状态
- 工作区干净；`.env`（LLM_API_KEY、LLM_CHAT_MODEL=DeepSeek-Flash，已 gitignore）绝不提交；无绝对路径/密钥入库。
- 沙箱 PG 16.4 + pgvector 0.8.0，Redis 7.4.2（见 ops.log）；真实部署用 docker `pgvector/pgvector:pg16`。

## 3. 验证现状
- `mvn -B test`：BUILD SUCCESS；order-common 9/9 + order-mcp-server 35/35 + order-agent-app 23/23 = **67/67**（真实 PG/Redis/embo-01）；`kmode scan --root . --compact` exit 0。
- 切片 4 关键点：graph state 只放 JSON 可序列化值（`threadId` 查活跃上下文，别把 Spring Bean 塞 state）；只读 `evaluate_refund_policy` 不发 `tool_call`（写工具才发）；REST JSON 接口声明 `produces=application/json` 且阻塞调用切 boundedElastic；`FakeOrderToolGateway` 需写 `approval_tasks` 供 ApprovalService 查询，测试类 `@AfterEach` 删夹具表避免共用测试库跨模块 Flyway 撞表。
- BUG：若 PG 重启报 `server did not start in time`，看 pg.log——崩溃恢复 redo 可能超 pg_ctl 等待，进程其实已起。

## 4. 未决点与阻塞
- 待推进：切片 5 三栏 UI（对话+图节点/引用/MCP 追踪/账本+HITL 审批面板）；切片 6 eval 4 组评测与 README/面试文档；切片 4 的 Advisors 治理（PII/步数/Token/耗时）当前在 `AgentRunContext` 实现，未包 Spring AI `Advisor` 对象，待确认是否要补。
- 评测若走真实 LLM：`order-agent.llm.mode=real`（`OpenAiAgentLlmClient`），`auto` 失败降级 offline-rule。

## 5. 下一窗首条动作
- 确认 PG/Redis 存活；把本轮切片 4 + handoff 提交用 GitHub 连接器推远端 `main`（先核远端 SHA 与文件 blob SHA）并回读；然后开切片 5 三栏 UI 红测/实现。
