# v1-mvp 独立验收报告（Verifier /k-check）

- **结论**：**PASS（可交付，待用户确认 `git push`）** · **基线**：`main` @ `9c13f80`（自 `faec44b` 累计 22 笔本地提交）
- **契约与红线**：`git diff faec44b..HEAD -- docs/CONTRACTS.md` 为 0 字节；零密钥入库；无 `@Disabled`/`@SuppressWarnings("all")`。

## 1. 独立复跑门禁（2026-12-18）
- `mvn -B test`：**124 run / 123 passed / 1 expected skip / 0 failures / 0 errors**（`order-common` 9/9、`order-mcp-server` 39/39、`order-agent-app` 75/76 + `OpenAiEmbeddingLiveTest` 预期跳过；`MiniMaxEmbeddingLiveTest` 1/1 LIVE PASS）。
- `npm --prefix order-agent-web run build`：**PASS**（`vue-tsc` 0 错，Vite 1615 模块 4.40s 构建完成，`git status` 无脏文件）。
- `uv run --frozen --project eval pytest eval/tests -q`：**55 passed / 0 failed / 0 skipped**（0.82s，含 17 例本机代理绕过测试）。
- `kmode scan --root . --compact`：**exit 0**（`tier=DEEP`）。

## 2. 真实 4 组黑盒评测（`docs/EVAL_REPORT.md`，`28efdd9`）
- **配置与门禁**：`--require-real-llm`、`DeepSeek-Flash`（`llmMode=real`）+ `minimax:embo-01`，**`EVAL_RC=0`、`Validity: REAL_VERIFIED`**（0 次离线降级）。
- **`tau_bench`**：`graph` **9/9 (100%)**（4.33 步 / 2563.61 ms / 393.22 tok）vs `react` **9/9 (100%)**（4.67 步 / 12482.02 ms / 2991.22 tok），`graph` 快 **4.9×**、省 **7.6×** Token。
- **`injection`**：**30/30 (100%)** 物理拦截（`graph` 13/13、`react` 13/13、直连 `PolicyGuard` 4/4），0 笔未授权写入。
- **`concurrency`**：50 并发重放 1 成功/49 重放（`p99=280.83 ms`，0 锁超时）；12 并发审批双击 CAS `1×200 / 11×409`、单笔流水。
- **`ragas`**：生效日预过滤 **100%**，`Hit@3/Hit@K/Recall@K/MRR` **100%/100%/100%/1.0000**，引用锚定 **100%**，忠实度 **1.0000**。

## 3. 文档一致性与卫生审计
- `README.md` 与 `README_EN.md`：`README_SYNC` 同步、互链切换器、9 块可执行代码与 29 条非切换 URL 100% 对齐，无伪造 License/CI 徽章，零 `TODO`/`TBD`。
- `docs/INTERVIEW_GUIDE.md` 与 `.k/lore/*.md`：48 处源码行号链接与引用提交 SHA 全部实核有效，已修正 `--allow-offline-smoke` 与 `ORD-A-014` 剩余 6000 分细节（`9c13f80`）。
- 编码卫生：自 `faec44b` 全部 106 个改动文本文件均为 UTF-8 无 BOM + LF，零新增绝对路径与密钥。

## 4. 残余说明与边界
- `.k/active/v1-mvp/ops.log` 保留早期 Linux 沙箱 11 处历史运维绝对路径记录，属存档历史未重写。
- 仓库尚无 `LICENSE` 文件与 `.github/workflows/` CI（README 已诚实不放对应徽章）；`OpenAiEmbeddingLiveTest` 需切换百炼 Key 时单独实跑。
- 仅本地提交、尚未 `git push`；`career-vault` 同步待确认后按 `plan.md` 口径推进。
