# Lore — WebFlux 阻塞卸载、RAG 重排/并发入库、静态资源 UTF-8 与本机代理卫生

- **日期 / 范围**：`2026-12-18` · `order-agent-app` + `eval/`（`AgentRestController`、`ApprovalController`、`RagRestController`、`PolicyReranker`、`PolicyIngestService`、`StaticCharsetWebFilter`、`eval/order_agent_eval/client.py`，提交 `eba2a62` / `34e8e37` / `4c5c1cb` / `508fa47` / `28efdd9`）
- **现象**：
  1. WebFlux 下 5 个同步调用 JDBC/HTTP 的接口直接在 Netty EventLoop 执行，高并发时拖垮 SSE 推送。
  2. `PolicyReranker` 标题加权未生效；并发调用 `POST /api/rag/ingest` 时抛出 PostgreSQL 主键/唯一键冲突错误。
  3. 迁移 Vue 3 + Vite 后 `/assets/*.css` 等静态资源缺少显式 UTF-8 Charset；本机终端存在 `ALL_PROXY` SOCKS 环境变量时，`eval/` 访问 `http://localhost:8080` 因缺 `socksio` 报错。
- **根因**：
  1. `AgentRestController`（`thread`/`threadEvents`）、`ApprovalController`（`list`）与 `RagRestController`（`search`/`ingest`）返回同步值未包裹 `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`。
  2. `PolicyReranker` 把 `title + " " + title + " " + content` 放入同一 `HashSet`，集合去重吞掉了标题 2× 权重；`policy_chunks` 同时有主键 `chunk_id` 与 `UNIQUE(shop_id, clause_id, policy_version)`，单目标 `ON CONFLICT (shop_id, clause_id, policy_version)` 在并发下仍可能撞主键。
  3. `StaticCharsetWebFilter` 仅匹配 `/` 与 `.html` 未覆盖 `.js`/`.mjs`/`.css`；`httpx.AsyncClient` 默认 `trust_env=True` 会将 `localhost` 请求错误路由到系统 SOCKS 代理。
- **永久防线**：
  1. 5 个阻塞端点全部卸载到 `Schedulers.boundedElastic()`，由 `WebFluxOffloadingTest` 5 项测试逐一断言运行在 `boundedElastic` 线程。
  2. `PolicyReranker` 拆分 `titleTokens`/`contentTokens` 按 `(2.0 * titleHits + 1.0 * contentHits) / (3.0 * queryTokens.size())` 计分（`PolicyRerankerTest.weightsTitleMatchesDoubleContentMatches`）；`PolicyIngestService` 引入 `ReentrantLock` + 无目标 `ON CONFLICT DO NOTHING` + `UPDATE`（`HybridPolicyRetrieverTest.concurrentIngestIsIdempotentWithoutDuplicateKeyError`）。
  3. `StaticCharsetWebFilter` 覆盖 `.html`/`.js`/`.mjs`/`.css`（仅 2xx 生效，由 `StaticUiTest.builtVueAssetsServeWithUtf8AndPreserveApiAndDecisionContracts` 断言）；`eval/order_agent_eval/client.py` 对 `localhost`/`127.0.0.1`/`::1` 自动设 `trust_env=False`（由 `eval/tests/test_client.py` 3 组参数化用例共 17 例锁定）。
