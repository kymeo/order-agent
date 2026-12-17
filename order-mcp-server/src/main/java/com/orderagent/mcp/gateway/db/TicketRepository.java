package com.orderagent.mcp.gateway.db;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class TicketRepository {

    private final JdbcTemplate jdbc;

    public TicketRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean existsById(String ticketId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM after_sales_tickets WHERE ticket_id = ?", Integer.class, ticketId);
        return count != null && count > 0;
    }

    public void insert(String ticketId, String orderId, String userId, String shopId, String type, String summary) {
        jdbc.update(
                "INSERT INTO after_sales_tickets(ticket_id, order_id, user_id, shop_id, type, status, summary, "
                        + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'OPEN', ?, now(), now())",
                ticketId, orderId, userId, shopId, type, summary);
    }
}
