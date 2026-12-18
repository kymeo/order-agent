# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`，本地与 `origin/main` 均同步于 `faec44b`（旧记录 `628cbd0`/`a7cf637` 已合并压缩为 `faec44b`）。
- 进度：切片 1–5 均已实现（含三栏 UI `static/{index.html,styles.css,app.js}`），切片 5 全量 `mvn -B test` 待补跑。

## 2. 已改文件与状态
- 本次刷新前工作区干净；当前仅更新 `.k/active/v1-mvp/plan.md`（41 行，补录切片 5a–5c）与 `.k/active/v1-mvp/handoff.md`，未改 `docs/CONTRACTS.md` 与业务代码、未提交。
- `.env` 未创建（绝不入库）；无绝对路径与密钥；`kmode scan --root . --compact` exit 0。

## 3. 验证现状
- 切片 4 基线 67/67；切片 5 原沙箱定向测试全绿（`StaticUiTest` 2/2、`McpToolResultParserTest` 6/6、`OrderAgentOrchestratorTest` 9/9、`AgentRestControllerTest` 3/3），`faec44b` 全量 `mvn -B test` 尚未复跑。
- `.k/active/v1-mvp/ops.log` 留有 6 条原 Linux 沙箱未闭环记录，在当前 macOS 宿主机已过期，待新环境就绪后清理/归档。

## 4. 未决点与阻塞
- 已拍板写入 `plan.md`：`1a/2a/3a/4a` 均已确认并落盘（切片 5a 修 6 项债、切片 5b 补 Spring AI `CallAdvisor` 链、切片 5c 补真实 `mode=react`、`docs/CONTRACTS.md` 不变）。
- 环境阻塞（macOS arm64，418 GiB 可用，零离线工具链）：`sudo -n` 不可用，安装 Homebrew 需用户在终端交互输密码；之后再装 JDK 21、Maven、PG 16 + `pgvector`（含 `order_agent` 与 `order_agent_test` 双库）、Redis、`uv`、`node`；无本地 Java 演示进程；`.env` 缺失（仅阻塞切片 6 真实 LLM/Embedding 评测）。
- 切片 6 及前置待建：切片 5 全量回归、切片 5a–5c、`eval/` 4 组评测 + 真实 LLM E2E、`README.md`、`docs/INTERVIEW_GUIDE.md`、`.k/lore/`、验证报告 `test.md`（<= 30 行）。

## 5. 下一窗首条动作
- 用户确认新 `plan.md` 并在终端安装 Homebrew（需交互输密码）后，自动完成工具链与双库初始化并进 `/k-build`：先补切片 5 全量 `mvn -B test`，再顺序推进切片 5a → 5b → 5c → 6。
