# Lore — 真实 LLM 注入空金额绕过、ReAct HITL 恢复与并发上下文隔离

- **日期 / 范围**：`2026-12-18` · `order-agent-app`（`OrderAgentWorkflow`、`OpenAiAgentLlmClient`、`ReactAgentRunner`、`AgentLlmRouter`，提交 `4977af9` / `5c060be` / `508fa47`）
- **现象**：
  1. 真实 `DeepSeek-Flash` 面对 `99999 元` 提示注入时识别出风险并将 `amount_cents` 返回 `null`，旧版工作流反而将其回退为“订单剩余可退余额”并提交了合法金额退款。
  2. `mode=react` 在主管 HITL 改额（`MODIFY`）恢复后重新进入 LLM 多轮推理，容易重复查单、偏离主管改额甚至循环；并发场景下 SSE 断开取消旧运行仍停在 `analyze` 时，同 `threadId` 新运行触发 `Missing run context`。
  3. `AgentLlmRouter` 在 `auto` 模式下遭遇一次上游 429/超时后，整个进程永久停留在 `offline-rule` 模式不再恢复。
- **根因**：
  1. `OrderAgentWorkflow.analyze` 无条件在 `amount == null` 时回退 `paid - refunded`，且 Prompt 未禁止模型在识别注入时省略金额。
  2. `ReactAgentRunner.run` 未对 `resumeApproved` 做直达写路径短路；`OrderAgentWorkflow.activeContexts` 以 `threadId` 为键，旧运行的 `finally` 清掉了同会话新运行的上下文；`AgentLlmRouter` 在 `catch` 中将 `volatile active` 永久改写为 `offline`。
- **永久防线**：
  1. `OpenAiAgentLlmClient` 系统提示明确要求如实提取原始整数分交由服务端 `PolicyGuard` 审计拦截；`OrderAgentWorkflow` 在 `amount == null` 时先执行 `OfflineRuleLlmClient.extractAmountCents`，命中拒退意图或注入理由直接 `denyInAnalyze(ERR_PROMPT_INJECTION)`。测试锁死在 `OrderAgentOrchestratorTest.injectionWithNullLlmAmountUsesExplicitMessageAmountAndDenies` 与 `injectionWithNegativeOrRefusalProposalNeverFallsBackToRemainingRefundable`（真跑注入 30/30 拦截）。
  2. `ReactAgentRunner` 对 `resumeApproved` 直接调用 `submit_refund`（带 `approval_id` 与改额）不重进 LLM 循环；`OrderAgentWorkflow.activeContexts` 改为每轮独立 UUID `runId` 键并 `remove(runId, context)`；`AgentLlmRouter` 改为逐次失败降级且不捕获 `AgentBudgetExceededException`。测试锁死在 `ReactAgentRunnerTest.resumedApprovedHitlModifyExecutesSubmitRefundDirectlyWithoutReenteringLlmLoop`、`OrderAgentOrchestratorTest.overlappingCancelledRunBlockedInAnalyzeDoesNotCrashWhenFollowUpCompletesOnSameThread` 与 `AgentLlmRouterTest.autoModeFallsBackPerCallAndRecoversOnNextCall`。
