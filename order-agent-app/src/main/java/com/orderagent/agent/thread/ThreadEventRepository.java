package com.orderagent.agent.thread;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orderagent.common.dto.AgentStreamEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;

@Repository
public class ThreadEventRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public ThreadEventRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void append(String threadId, AgentStreamEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            jdbc.update("INSERT INTO thread_events (thread_id, event_json) VALUES (?, CAST(? AS jsonb))",
                    threadId, json);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Failed to serialize thread event", error);
        }
    }

    public List<AgentStreamEvent> list(String threadId) {
        List<String> rows = jdbc.queryForList(
                "SELECT event_json::text FROM thread_events WHERE thread_id = ? ORDER BY id", String.class, threadId);
        List<AgentStreamEvent> events = new ArrayList<>(rows.size());
        for (String json : rows) {
            try {
                events.add(objectMapper.readValue(json, AgentStreamEvent.class));
            } catch (JsonProcessingException error) {
                throw new IllegalStateException("Corrupt event row for thread " + threadId, error);
            }
        }
        return events;
    }
}
