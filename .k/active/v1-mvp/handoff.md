# v1-mvp 交接单（handoff）

## 1. 阶段与目标
- 契约：`.k/active/v1-mvp/plan.md`、`docs/CONTRACTS.md`；分支 `main`；本地 HEAD `37af783`（+ docs 提交）。
- 已完成：切片 1（骨架/order-common）；切片 2a：Flyway biz schema（9 表 + 整数分/状态/唯一约束 + 索引）+ 合成种子（3 店铺 × 20 订单、6 政策版本、3 工单、钱包；日期固定 BUSINESS_DATE=2026-12-16）。

## 2. 工作区与卫生状态
- 工作区干净；`.env`（含 LLM_API_KEY，已 gitignore，绝不提交）；`.local-runtime/`、`target/` 已忽略；`.gitignore` 已放行 `.k/active/*/ops.log`。

## 3. 验证现状
- `mvn -B test`：BUILD SUCCESS；PolicyGuardTest 9/9 + BizSchemaMigrationTest 7/7（真实 PG 16.4 的 `order_agent_test` 上 Flyway clean + migrate）；`kmode scan --root . --compact` 通过。
- 沙箱工具链（默认无 Java/Maven/Docker，已装在 repo 外 `/workspace/.tools`）：JDK 21.0.5 + Maven 3.9.9（用 `/workspace/.tools/bin/mvn`，仓库 `/workspace/.home/.m2/repository`，阿里云镜像）；PG 16.4 二进制（用户 `pguser`，数据 `.local-runtime/pgdata`，127.0.0.1:5432，db `order_agent`/`order_agent_test`，角色 `order_agent`）；Redis 7.4.2（源码编译，127.0.0.1:6379）——二者均已启动。
- LLM：新订阅 Key 已验证可用（`GET /v1/models` 含 `DeepSeek-Flash`、`MiniMax-M4` 等；chat 探测 HTTP 200），`.env` 已设 `LLM_CHAT_MODEL=DeepSeek-Flash`；尚未接入 agent-app。

## 4. 未决点与阻塞
- 待推进：2b 写网关（PolicyGuard + operation_id 账本 + Redisson 锁 + PG FOR UPDATE/CAS + 独立 Bean 事务）；2c Streamable HTTP MCP；2d Redis Stream 回调 + DLQ；切片 3-6（混合 RAG / StateGraph+HITL / UI / eval）。
- 写网关前需先定口径：`submit_refund` 成功后的退款回调由谁产生（模拟支付渠道/管理端注入）、ledger 响应何时写 `SUCCEEDED`（CONTRACTS §2-§3 未细化，不动契约核心项）。

## 5. 下一窗首条动作
- `/k-save resume`；核对 `git log --oneline -3` 与本地 PG/Redis 存活；然后写 `submit_refund` 写网关红测（账本去重/重放 + 锁 + 状态机 CAS + 金额不变量）并实现。
