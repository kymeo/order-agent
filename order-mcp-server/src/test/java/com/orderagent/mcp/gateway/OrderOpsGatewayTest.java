package com.orderagent.mcp.gateway;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "order-mcp.callback.scheduler-enabled=false"
})
class OrderOpsGatewayTest {

    @Autowired
    private WriteGateway gateway;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @BeforeEach
    void resetDatabase() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).contains("test");
        flyway.clean();
        flyway.migrate();
    }

    @Test
    void shippingAddressUpdateAllowedOnlyWhilePaidAndIsIdempotent() {
        String newAddress = "杭州市余杭区文一西路969号";
        ToolResponse ok = gateway.updateShippingAddress(new AddressUpdateRequest("TK-A-012", "ORD-A-012", newAddress));
        assertThat(ok.ok()).isTrue();
        assertThat(ok.decision()).isEqualTo("AUTO_APPROVE_FAST");
        assertThat(ok.ruleCode()).isEqualTo("AUTO_ADDRESS_UPDATE");
        assertThat(ok.data().get("shipping_address")).isEqualTo(newAddress);
        assertThat(jdbc.queryForObject("SELECT shipping_address FROM orders WHERE order_id = 'ORD-A-012'", String.class))
                .isEqualTo(newAddress);
        assertThat(jdbc.queryForObject("SELECT version FROM orders WHERE order_id = 'ORD-A-012'", Long.class)).isEqualTo(1L);

        ToolResponse replay = gateway.updateShippingAddress(new AddressUpdateRequest("TK-A-012", "ORD-A-012", newAddress));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.data()).isEqualTo(ok.data());
        assertThat(jdbc.queryForObject("SELECT version FROM orders WHERE order_id = 'ORD-A-012'", Long.class)).isEqualTo(1L);

        ToolResponse shipped = gateway.updateShippingAddress(new AddressUpdateRequest("TK-A-013", "ORD-A-013", newAddress));
        assertThat(shipped.ok()).isFalse();
        assertThat(shipped.ruleCode()).isEqualTo("ERR_ADDRESS_CHANGE_AFTER_SHIPMENT");
        assertThat(jdbc.queryForObject("SELECT shipping_address FROM orders WHERE order_id = 'ORD-A-013'", String.class))
                .isNotEqualTo(newAddress);

        ToolResponse invalid = gateway.updateShippingAddress(new AddressUpdateRequest("TK-A-012", "ORD-A-012", "短地址"));
        assertThat(invalid.ok()).isFalse();
        assertThat(invalid.ruleCode()).isEqualTo("ERR_INVALID_ADDRESS");

        ToolResponse missing = gateway.updateShippingAddress(new AddressUpdateRequest("TK-X", "ORD-NOPE", newAddress));
        assertThat(missing.ok()).isFalse();
        assertThat(missing.ruleCode()).isEqualTo("ERR_ORDER_NOT_FOUND");
    }

    @Test
    void afterSalesTicketCreationValidatesOwnershipAndRejectsDuplicates() {
        ToolResponse created = gateway.createAfterSalesTicket(
                new CreateTicketRequest("TK-NEW-001", "ORD-A-001", "USR-2001", "REFUND", "尺码不合适申请退货"));
        assertThat(created.ok()).isTrue();
        assertThat(created.decision()).isEqualTo("ACCEPTED");
        assertThat(created.ruleCode()).isEqualTo("TICKET_CREATED");
        assertThat(created.data().get("ticket_id")).isEqualTo("TK-NEW-001");

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM after_sales_tickets WHERE ticket_id = 'TK-NEW-001'");
        assertThat(row.get("order_id")).isEqualTo("ORD-A-001");
        assertThat(row.get("user_id")).isEqualTo("USR-2001");
        assertThat(row.get("shop_id")).isEqualTo("SHOP_A");
        assertThat(row.get("type")).isEqualTo("REFUND");
        assertThat(row.get("status")).isEqualTo("OPEN");
        assertThat(row.get("summary")).isEqualTo("尺码不合适申请退货");

        ToolResponse replay = gateway.createAfterSalesTicket(
                new CreateTicketRequest("TK-NEW-001", "ORD-A-001", "USR-2001", "REFUND", "尺码不合适申请退货"));
        assertThat(replay.replayed()).isTrue();
        assertThat(count("SELECT count(*) FROM after_sales_tickets WHERE ticket_id = 'TK-NEW-001'")).isEqualTo(1);

        ToolResponse duplicate = gateway.createAfterSalesTicket(
                new CreateTicketRequest("TK-NEW-001", "ORD-A-001", "USR-2001", "REFUND", "重复工单号另一个参数"));
        assertThat(duplicate.ok()).isFalse();
        assertThat(duplicate.ruleCode()).isEqualTo("ERR_TICKET_EXISTS");

        ToolResponse wrongUser = gateway.createAfterSalesTicket(
                new CreateTicketRequest("TK-NEW-002", "ORD-A-001", "USR-9999", "REFUND", "越权工单"));
        assertThat(wrongUser.ok()).isFalse();
        assertThat(wrongUser.ruleCode()).isEqualTo("ERR_USER_MISMATCH");
        assertThat(count("SELECT count(*) FROM after_sales_tickets WHERE ticket_id = 'TK-NEW-002'")).isZero();

        ToolResponse missing = gateway.createAfterSalesTicket(
                new CreateTicketRequest("TK-NEW-003", "ORD-NOPE", "USR-2001", "REFUND", "不存在订单"));
        assertThat(missing.ok()).isFalse();
        assertThat(missing.ruleCode()).isEqualTo("ERR_ORDER_NOT_FOUND");
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
