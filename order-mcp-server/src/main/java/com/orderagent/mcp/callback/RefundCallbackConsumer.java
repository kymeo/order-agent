package com.orderagent.mcp.callback;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.mcp.config.OrderMcpProperties;
import org.redisson.api.AutoClaimResult;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.StreamMessageId;
import org.redisson.client.codec.StringCodec;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Redis Stream consumer for refund callbacks: reclaims idle PEL entries via XAUTOCLAIM, retries
 * with exponential backoff and moves exhausted messages into refund_callback_dlq before XACK.
 */
@Component
public class RefundCallbackConsumer {

    private static final int BATCH_SIZE = 10;

    private final StringRedisTemplate redis;
    private final RedissonClient redissonClient;
    private final OrderMcpProperties properties;
    private final RefundCallbackHandler handler;
    private final RefundCallbackDlqRepository dlqRepository;
    private final ObjectMapper objectMapper;
    private final String consumerName;

    public RefundCallbackConsumer(StringRedisTemplate redis,
                                  RedissonClient redissonClient,
                                  OrderMcpProperties properties,
                                  RefundCallbackHandler handler,
                                  RefundCallbackDlqRepository dlqRepository,
                                  ObjectMapper objectMapper) {
        this.redis = redis;
        this.redissonClient = redissonClient;
        this.properties = properties;
        this.handler = handler;
        this.dlqRepository = dlqRepository;
        this.objectMapper = objectMapper;
        this.consumerName = "order-mcp-consumer-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public int pollOnce() {
        ensureGroup();
        String streamKey = properties.getCallback().getStreamKey();
        String group = properties.getCallback().getGroup();
        int processed = reclaimPending(streamKey, group);
        List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                Consumer.from(group, consumerName),
                StreamReadOptions.empty().count(BATCH_SIZE),
                StreamOffset.create(streamKey, ReadOffset.lastConsumed()));
        if (records != null && !records.isEmpty()) {
            for (MapRecord<String, Object, Object> record : records) {
                process(record);
            }
            processed += records.size();
        }
        return processed;
    }

    private int reclaimPending(String streamKey, String group) {
        long minIdleMs = Math.max(0L, properties.getCallback().getClaimMinIdleMs());
        RStream<String, String> stream = redissonClient.getStream(streamKey, StringCodec.INSTANCE);
        AutoClaimResult<String, String> claimed;
        try {
            claimed = stream.autoClaim(group, consumerName, minIdleMs, TimeUnit.MILLISECONDS,
                    StreamMessageId.MIN, BATCH_SIZE);
        } catch (RuntimeException e) {
            String message = e.getMessage();
            if (message != null && (message.contains("NOGROUP") || message.contains("no such key"))) {
                return 0;
            }
            throw e;
        }
        if (claimed == null || claimed.getMessages() == null || claimed.getMessages().isEmpty()) {
            return 0;
        }
        int processed = 0;
        for (Map.Entry<StreamMessageId, Map<String, String>> entry : claimed.getMessages().entrySet()) {
            Map<Object, Object> body = entry.getValue() == null
                    ? Map.of()
                    : new LinkedHashMap<>(entry.getValue());
            MapRecord<String, Object, Object> record = MapRecord.create(streamKey, body)
                    .withId(RecordId.of(entry.getKey().toString()));
            process(record);
            processed++;
        }
        return processed;
    }

    void ensureGroup() {
        String streamKey = properties.getCallback().getStreamKey();
        String group = properties.getCallback().getGroup();
        try {
            redis.opsForStream().createGroup(streamKey, ReadOffset.from("0"), group);
        } catch (RuntimeException e) {
            String message = e.getMessage();
            if (message == null || !message.contains("BUSYGROUP")) {
                throw e;
            }
        }
    }

    private void process(MapRecord<String, Object, Object> record) {
        Map<String, Object> payload = new LinkedHashMap<>();
        record.getValue().forEach((key, value) -> payload.put(String.valueOf(key), value));
        int maxAttempts = Math.max(1, properties.getCallback().getMaxAttempts());
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                handler.handle(payload);
                acknowledge(record);
                return;
            } catch (RuntimeException ex) {
                if (attempt >= maxAttempts) {
                    recordDeadLetter(payload, ex, attempt);
                    acknowledge(record);
                    return;
                }
                sleepBackoff(attempt);
            }
        }
    }

    private void recordDeadLetter(Map<String, Object> payload, RuntimeException ex, int attempts) {
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            payloadJson = String.valueOf(payload);
        }
        Object operationId = payload.get("operation_id");
        String lastError = ex.getClass().getSimpleName() + ": "
                + (ex.getMessage() == null ? "" : ex.getMessage());
        dlqRepository.insert(operationId == null ? null : String.valueOf(operationId), payloadJson, lastError, attempts);
    }

    private void acknowledge(MapRecord<String, Object, Object> record) {
        redis.opsForStream().acknowledge(
                properties.getCallback().getStreamKey(),
                properties.getCallback().getGroup(),
                record.getId());
    }

    private void sleepBackoff(int attempt) {
        long delay = properties.getCallback().getBaseBackoffMs() * (1L << Math.min(attempt - 1, 10));
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while backing off refund callback", e);
        }
    }
}
