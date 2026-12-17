package com.orderagent.agent.thread;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class GraphCheckpointRepository {

    private static final String UPSERT_SQL = "INSERT INTO graph_checkpoints "
            + "(thread_id, ticket_id, user_id, order_id, shop_id, status, approval_id, state_json) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
            + "ON CONFLICT (thread_id) DO UPDATE SET ticket_id = EXCLUDED.ticket_id, user_id = EXCLUDED.user_id, "
            + "order_id = EXCLUDED.order_id, shop_id = EXCLUDED.shop_id, status = EXCLUDED.status, "
            + "approval_id = EXCLUDED.approval_id, state_json = EXCLUDED.state_json, updated_at = now()";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public GraphCheckpointRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void save(ThreadState state) {
        String json;
        try {
            json = objectMapper.writeValueAsString(state.data() == null ? Map.of() : state.data());
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Failed to serialize checkpoint state", error);
        }
        jdbc.update(UPSERT_SQL, state.threadId(), state.ticketId(), state.userId(), state.orderId(),
                state.shopId(), state.status(), state.approvalId(), json);
    }

    public Optional<ThreadState> find(String threadId) {
        List<ThreadState> rows = jdbc.query(
                "SELECT thread_id, ticket_id, user_id, order_id, shop_id, status, approval_id, "
                        + "state_json::text AS state_json, created_at, updated_at "
                        + "FROM graph_checkpoints WHERE thread_id = ?",
                (resultSet, rowNum) -> mapRow(resultSet), threadId);
        return rows.stream().findFirst();
    }

    private ThreadState mapRow(ResultSet resultSet) throws SQLException {
        String json = resultSet.getString("state_json");
        Map<String, Object> data;
        try {
            data = json == null || json.isBlank() ? Map.of()
                    : objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
                    });
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Corrupt checkpoint state for thread "
                    + resultSet.getString("thread_id"), error);
        }
        return new ThreadState(
                resultSet.getString("thread_id"),
                resultSet.getString("ticket_id"),
                resultSet.getString("user_id"),
                resultSet.getString("order_id"),
                resultSet.getString("shop_id"),
                resultSet.getString("status"),
                resultSet.getString("approval_id"),
                data,
                toInstant(resultSet.getTimestamp("created_at")),
                toInstant(resultSet.getTimestamp("updated_at")));
    }

    private Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
