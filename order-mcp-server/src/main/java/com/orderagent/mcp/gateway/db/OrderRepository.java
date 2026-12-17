package com.orderagent.mcp.gateway.db;

import com.orderagent.common.state.OrderStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class OrderRepository {

    private static final String COLUMNS = "order_id, shop_id, user_id, item_name, category, paid_amount_cents, "
            + "refunded_amount_cents, status, order_date, delivered_date, vip_member, high_risk_flag, opened_package, "
            + "shipping_address, tracking_no, logistics_status, version, updated_at";

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<OrderRow> findById(String orderId) {
        List<OrderRow> rows = jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE order_id = ?", this::map, orderId);
        return rows.stream().findFirst();
    }

    public List<OrderRow> findByUserId(String userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE user_id = ? ORDER BY order_date DESC, order_id",
                this::map, userId);
    }

    public Optional<OrderRow> findByIdForUpdate(String orderId) {
        List<OrderRow> rows = jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE order_id = ? FOR UPDATE", this::map, orderId);
        return rows.stream().findFirst();
    }

    public int transitionStatus(String orderId, long expectedVersion, OrderStatus nextStatus) {
        return jdbc.update(
                "UPDATE orders SET status = ?, version = version + 1, updated_at = now() "
                        + "WHERE order_id = ? AND version = ?",
                nextStatus.name(), orderId, expectedVersion);
    }

    public int updateAddress(String orderId, long expectedVersion, String newAddress) {
        return jdbc.update(
                "UPDATE orders SET shipping_address = ?, version = version + 1, updated_at = now() "
                        + "WHERE order_id = ? AND version = ?",
                newAddress, orderId, expectedVersion);
    }

    public int applyRefundSuccess(String orderId, long expectedVersion, long newRefundedCents, OrderStatus newStatus) {
        return jdbc.update(
                "UPDATE orders SET refunded_amount_cents = ?, status = ?, version = version + 1, updated_at = now() "
                        + "WHERE order_id = ? AND version = ?",
                newRefundedCents, newStatus.name(), orderId, expectedVersion);
    }

    public int bumpVersion(String orderId, long expectedVersion) {
        return jdbc.update(
                "UPDATE orders SET version = version + 1, updated_at = now() WHERE order_id = ? AND version = ?",
                orderId, expectedVersion);
    }

    private OrderRow map(ResultSet rs, int rowNum) throws SQLException {
        return new OrderRow(
                rs.getString("order_id"),
                rs.getString("shop_id"),
                rs.getString("user_id"),
                rs.getString("item_name"),
                rs.getString("category"),
                rs.getLong("paid_amount_cents"),
                rs.getLong("refunded_amount_cents"),
                OrderStatus.valueOf(rs.getString("status")),
                rs.getObject("order_date", LocalDate.class),
                rs.getObject("delivered_date", LocalDate.class),
                rs.getBoolean("vip_member"),
                rs.getBoolean("high_risk_flag"),
                rs.getBoolean("opened_package"),
                rs.getString("shipping_address"),
                rs.getString("tracking_no"),
                rs.getString("logistics_status"),
                rs.getLong("version"),
                rs.getObject("updated_at", OffsetDateTime.class));
    }
}
