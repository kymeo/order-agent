# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`（未改动）；分支 `main` 本地领先 `origin/main`（`faec44b`）共 23 笔原子提交（含本次验收收尾）。
- 进度：切片 1–6 全量收口封板——5a 修债、5b `CallAdvisor` 链、5c `ReactAgentRunner`、5d Vue 3 + TS 前端、5e 双 Embedding、6 黑盒评测与中英双语文档/面试指南/Lore/独立验收全部完成。

## 2. 已改文件与状态
- 新增交付：`order-agent-web/`、`deploy/nginx.conf.example`、`scripts/build-web.sh`、`eval/`、`README.md`、`README_EN.md`、`docs/EVAL_REPORT.md`、`docs/INTERVIEW_GUIDE.md`、`docs/assets/console-demo.png`、`.k/lore/*.md`、`.k/active/v1-mvp/test.md`。
- 仓库卫生：UTF-8 无 BOM + LF，零新增绝对路径与密钥，`.env` 未入库，`kmode scan --root . --compact` exit 0，本地工作区干净，尚未 `git push`。

## 3. 验证现状
- 独立复跑（`test.md`）：`mvn -B test` **123/124 通过 + 1 预期跳过**（`MiniMaxEmbeddingLiveTest` LIVE PASS）；`npm --prefix order-agent-web run build` PASS；`pytest eval/tests` **55/55** PASS。
- 真实 4 组黑盒评测（`28efdd9`，`DeepSeek-Flash` + `minimax:embo-01`，`--require-real-llm`）：**`EVAL_RC=0` / `REAL_VERIFIED`**——`tau_bench` `graph`/`react` 均 9/9（`graph` 快 4.9×、省 7.6× Token）、`injection` 30/30 拦截、`concurrency` 50 并发 1 成功/49 重放 + 12 并发审批 `1×200/11×409`、`ragas` 100%/1.0000。
- GitHub About 中文简介已同步至 `kymeo/order-agent` 与 `kymeo/data-agent`。

## 4. 未决点与阻塞
- 待用户确认后方可 `git push origin main`（按 `.k/config.json` 写远端门禁，本次严格未推）。
- 遗留说明：`.k/active/v1-mvp/ops.log` 存有早期 Linux 沙箱历史路径；仓库暂缺 `LICENSE` 与 GitHub Actions CI；`career-vault` 四处同步待按需推进。

## 5. 下一窗首条动作
- 用户确认发布后执行 `git push origin main`，并按需决定是否补充 `LICENSE` / GitHub Actions CI 及同步 `career-vault`。
