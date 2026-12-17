# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`；本地 HEAD 见 `git log`（本轮 628cbd0 后端修复 + a7cf637 三栏 UI + 本条 docs）；远端基线 `7b779c5`。
- 已完成：切片 1、2a–2d、3a、4（StateGraph/Checkpoint/HITL/SSE）；**切片 5 三栏 UI**（`static/{index.html,styles.css,app.js}`，三剧本 fast/hitl/deny、运行轨迹、审批改额/拒绝 + 账本 tab）已实现并 Playwright 真机验证。

## 2. 工作区与卫生状态
- 工作区干净；`.env`（LLM_API_KEY）绝不提交；无绝对路径/密钥入库；`kmode scan --root . --compact` exit 0；`node --check app.js` 通过。
- 沙箱 PG 16.4 + pgvector 0.8.0、Redis 7.4.2；本地演示 java 进程必须停掉再跑 mvn test（否则占满 PG 连接）。

## 3. 验证现状
- 本轮定向测试全绿：`StaticUiTest` 2/2、`McpToolResultParserTest` 6/6、`OrderAgentOrchestratorTest` 9/9（含数组日期用例）、`AgentRestControllerTest` 3/3。
- 全量 `mvn -B test` 本轮因额度中断（跑到 order-mcp-server `RefundCallbackFlowTest` 5/5 通过、`BizSchemaMigrationTest` 7/7 通过后停止）；切片 4 基线 67/67。**下窗先补全量复跑**。
- 本轮修掉的隐患：`McpToolResultParser` 解包 Spring AI MCP content 数组；审批续跑从 `analyze` 直跳 `submit_refund`（`routeAfterAnalyze` 加 `submit` 分支，新边 `analyze -> submit_refund`）；MCP JSON `LocalDate` 数组形态（`dateValue`）；`PolicyBootstrapRunner` 启动 ingest 政策语料；`FakeOrderToolGateway` 对齐预占/恢复语义 + `ORD-B-008`。
- 真机验证脚本 `/workspace/.local-runtime/ui_probe.py`（fast 印章“秒退通过”、citations 5；hitl 待审批→改额 150.00 后“已批准退款”、ledger 3 行；deny 拒退）。

## 4. 未决点与阻塞
- 待推进：全量测试复跑确认全绿；切片 6 eval 4 组评测、README、`docs/INTERVIEW_GUIDE.md`、`.k/lore/`；Advisors 治理是否补 Spring AI `Advisor` 对象待确认。

## 5. 下一窗首条动作
- 确认 PG/Redis 存活 → 后台全量 `mvn -B test` 写日志确认全绿 → 开切片 6。
