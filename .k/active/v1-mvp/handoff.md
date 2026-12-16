# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`；当前基础切片已完成（见 `git log --oneline`）。
- 已过绿切片：Kmode 建场、多模块 Maven 与 `docker-compose.yml`/`scripts/`、`order-common`（金额分/状态机/幂等键/PolicyGuard/PII）、服务骨架与 3 店铺 6 版本政策矩阵。

## 2. 工作区与卫生状态
- 工作区干净；`.env`、`.local-runtime/`、`target/` 均已 `.gitignore`，全仓零绝对路径、UTF-8 无 BOM + LF。

## 3. 验证现状
- `mvn -B test`：4 模块编译通过，`PolicyGuardTest` 9/9 通过、0 失败、0 跳过；`kmode scan --root . --compact` 通过。
- `pwsh -File scripts/dev-up.ps1` 实测本地 PG 16.8（pgvector 1.0.0）与 Redis 8.12.2 就绪。
- 外部 LLM 现状：MiniMax 订阅 Key（`https://api.minimaxi.com`）实测返回 429（错误码 2056，Token Plan 额度耗尽），待刷新后接入真模型评测。

## 4. 未决点与下一步范围
- 待推进切片：① `order-mcp-server`（Flyway/写网关/Redisson+CAS/Streamable MCP/Redis Stream DLQ）；② `order-agent-app`（混合 RAG + StateGraph/PG Checkpoint/HITL/SSE 取消/Advisors）；③ 三栏演示 UI；④ `eval/` 4 组实测评测与独立 Verifier。

## 5. 新机 3 行冷启动与下窗唯一入口
```sh
cp .env.example .env && docker compose up -d   # 无 Docker 用 pwsh -File scripts/dev-up.ps1
mvn -B test                                    # 校验 Java 21 环境与 order-common 9/9 单测
# 下一窗首条动作：运行 /k-save resume，随后按 docs/CONTRACTS.md 启动 order-mcp-server 写网关 TDD 切片
```
