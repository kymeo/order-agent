package com.orderagent.mcp.web;

import com.orderagent.mcp.config.OrderMcpProperties;
import com.orderagent.mcp.gateway.RefundRequest;
import com.orderagent.mcp.gateway.ToolResponse;
import com.orderagent.mcp.gateway.WriteGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class OrderRestController {

    private static final Logger log = LoggerFactory.getLogger(OrderRestController.class);
    private static final int DEFAULT_LIMIT = 200;
    private static final int MAX_LIMIT = 500;

    private final WriteGateway writeGateway;
    private final AdminQueryRepository adminQueryRepository;
    private final DemoResetService demoResetService;
    private final StringRedisTemplate redis;
    private final OrderMcpProperties properties;

    public OrderRestController(WriteGateway writeGateway,
                               AdminQueryRepository adminQueryRepository,
                               DemoResetService demoResetService,
                               StringRedisTemplate redis,
                               OrderMcpProperties properties) {
        this.writeGateway = writeGateway;
        this.adminQueryRepository = adminQueryRepository;
        this.demoResetService = demoResetService;
        this.redis = redis;
        this.properties = properties;
    }

    @PostMapping("/refunds")
    public ToolResponse submitRefund(@RequestBody(required = false) RefundApiRequest request) {
        if (request == null) {
            return new ToolResponse(false, null, "DENY", "ERR_INVALID_ARGUMENT",
                    "request body is required", Map.of(), false);
        }
        return writeGateway.submitRefund(new RefundRequest(
                request.ticketId(), request.orderId(),
                request.amountCents() == null ? 0L : request.amountCents(),
                request.reason(), request.approvalId()));
    }

    @GetMapping("/admin/orders")
    public List<Map<String, Object>> orders(@RequestParam(defaultValue = "200") int limit) {
        return adminQueryRepository.orders(clamp(limit));
    }

    @GetMapping("/admin/refunds")
    public List<Map<String, Object>> refunds(@RequestParam(defaultValue = "200") int limit) {
        return adminQueryRepository.refunds(clamp(limit));
    }

    @GetMapping("/admin/ledger")
    public List<Map<String, Object>> ledger(@RequestParam(defaultValue = "200") int limit) {
        return adminQueryRepository.ledger(clamp(limit));
    }

    @GetMapping("/admin/transactions")
    public List<Map<String, Object>> transactions(@RequestParam(defaultValue = "200") int limit) {
        return adminQueryRepository.transactions(clamp(limit));
    }

    @GetMapping("/admin/wallets")
    public List<Map<String, Object>> wallets(@RequestParam(defaultValue = "200") int limit) {
        return adminQueryRepository.wallets(clamp(limit));
    }

    @GetMapping("/admin/approvals")
    public List<Map<String, Object>> approvals(@RequestParam(defaultValue = "200") int limit) {
        return adminQueryRepository.approvals(clamp(limit));
    }

    @GetMapping("/admin/dlq")
    public List<Map<String, Object>> dlq(@RequestParam(defaultValue = "200") int limit) {
        return adminQueryRepository.dlq(clamp(limit));
    }

    @PostMapping("/admin/demo/reset")
    public Map<String, Object> resetDemo() {
        demoResetService.reset();
        try {
            redis.delete(properties.getCallback().getStreamKey());
        } catch (RuntimeException e) {
            log.warn("Demo reset could not clear callback stream: {}", e.getMessage());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reset", true);
        result.put("message", "Seed data restored");
        return result;
    }

    private int clamp(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
