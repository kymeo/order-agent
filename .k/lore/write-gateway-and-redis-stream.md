# Lore — WriteGateway 幂等账本、Redisson Watchdog 与 Redis Streams XAUTOCLAIM

- **日期 / 范围**：`2026-12-18` · `order-mcp-server`（`WriteGateway`、`OrderMcpProperties`、`RefundCallbackConsumer`，提交 `7309e29` / `51088cc`）
- **现象**：
  1. 写操作遇到数据库或网络瞬时异常后，重试同一 `operation_id` 永远返回旧的 `ERR_INTERNAL` 无法恢复；同时分布式锁使用固定租约三参 `tryLock(waitMs, leaseMs, MILLISECONDS)`，长尾事务存在提前释放风险。
  2. Redis Stream 回调消费者只读 `ReadOffset.lastConsumed()` 新消息，旧消费者崩溃遗留在 PEL 中的未 ACK 回调永不被重新接管；而 Spring Data Redis 3.5 的 `StreamOperations` 未直接提供 `autoClaim` 高层方法。
- **根因**：
  1. `WriteGateway.runWrite` 捕获 `RuntimeException` 后调用 `markFailed()` 将 `tool_execution_ledger.status` 写死为 `FAILED`，触发后续重试直接命中 `storedResponse()` 重放失败响应；且 `OrderMcpProperties.Lock.leaseMs` 原默认正数，关闭了 Redisson watchdog 自动续租。
  2. 缺少启动/轮询前对 PEL 的 `XAUTOCLAIM` 接管逻辑，导致进程异常退出后的未确认消息永久滞留。
- **永久防线**：
  1. `WriteGateway` 删除 `markFailed()`，瞬时异常仅记日志并保持账本 `IN_PROGRESS` 允许安全重试；`leaseMs` 默认改为 `-1L`，`leaseMs <= 0` 时调用两参 `lock.tryLock(waitMs, MILLISECONDS)` 启用 watchdog。回归锁死在 `WriteGatewayTest.transientFailureKeepsLedgerInProgressSoRetrySucceedsAndThirdCallReplays` 与 `defaultLockConfigUsesTwoArgTryLockForRedissonWatchdog`。
  2. `RefundCallbackConsumer.reclaimPending` 直接通过 `RedissonClient.getStream(streamKey, StringCodec.INSTANCE).autoClaim(...)` 接管超 `claimMinIdleMs` 的 PEL 消息，耗尽重试先写 `refund_callback_dlq` 再 `XACK`。回归锁死在 `RefundCallbackFlowTest.reclaimsPendingCallbackFromDeadConsumerViaXAutoClaim`。
