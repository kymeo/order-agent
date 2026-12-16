# 订单售后与退款处理 Agent — 项目规则入口

- **配置与边界**：见 `.k/config.json`（个人仓，远端目标 `https://github.com/kymeo/order-agent`，`.k/` 随仓同步支持跨机续接）。
- **业务术语真源**：见 `.k/glossary.md`（修改后原位更新，总长 ≤ 8 KB）；活期契约见 `.k/active/v1-mvp/plan.md`。
- **编码与提交硬约束**：
  - 严格 TDD 垂直切片：每过绿 1 个切片即做小步原子提交，禁攒大提交；提交前必跑精确 `unit_test_cmd` 并核查 `git diff --cached`。
  - Commit Message 统一单行 Conventional Commits：`<type>(<scope>): <短语>`（≤ 50 字符，无句号，type 仅 `feat/fix/refactor/test/docs/chore`）。
  - 跨机零摩擦：源码/脚本/配置禁写死本机绝对路径；全部文本 UTF-8 无 BOM + LF；严禁提交 `.env`/密钥/`target/`/`.venv/`/本地库数据。
  - 阶段里程碑或交接前必刷新 `.k/active/v1-mvp/handoff.md`（≤ 25 行），确保新机 `/k-save resume` 无缝续接。
- **资金与并发红线**：
  - 金额统一整数分（`long`）禁浮点；写操作先持 Redisson 锁，调用独立 Bean `@Transactional(rollbackFor = Exception.class)` 提交后再解锁。
  - 严禁大事务包裹耗时 LLM HTTP 调用；严禁同类自调用导致事务失效；写路径必过纯 Java `PolicyGuard` + `operation_id` 唯一账本 + PG 行锁 CAS。
  - 严禁拿 mock 冒充真实 LLM 评测指标；严禁删弱测试、`@Disabled` 或全局静音走捷径变绿。
