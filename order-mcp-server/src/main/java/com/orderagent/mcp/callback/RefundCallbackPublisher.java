package com.orderagent.mcp.callback;

import com.orderagent.mcp.config.OrderMcpProperties;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Simulated payment-channel callback producer. Called only after the submit_refund transaction commits.
 */
@Component
public class RefundCallbackPublisher {

    private final StringRedisTemplate redis;
    private final OrderMcpProperties properties;

    public RefundCallbackPublisher(StringRedisTemplate redis, OrderMcpProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public void publishSuccess(String operationId, String refundId, String txnId, long amountCents) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("operation_id", operationId);
        fields.put("refund_id", refundId);
        fields.put("txn_id", txnId);
        fields.put("outcome", "SUCCESS");
        fields.put("amount_cents", String.valueOf(amountCents));
        redis.opsForStream().add(StreamRecords.string(fields)
                .withStreamKey(properties.getCallback().getStreamKey()));
    }
}
