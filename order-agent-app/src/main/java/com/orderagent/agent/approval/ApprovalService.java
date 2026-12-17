package com.orderagent.agent.approval;

import com.orderagent.agent.orchestrator.AgentOrchestrator;
import com.orderagent.agent.orchestrator.AgentRunResult;
import com.orderagent.common.dto.ApprovalDecisionRequest;
import com.orderagent.common.dto.ApprovalTaskDto;
import com.orderagent.common.state.ApprovalStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * HITL approval decision service. Decisions are CAS-guarded (WHERE status='PENDING'); a duplicate click
 * returns the first result with 409, then the graph resumes on the original thread_id.
 */
@Service
public class ApprovalService {

    private static final String SELECT_COLUMNS = "SELECT approval_id, thread_id, ticket_id, order_id, shop_id, "
            + "requested_amount_cents, approved_amount_cents, rule_code, reason, status, supervisor_id, "
            + "supervisor_comment, created_at, decided_at FROM approval_tasks ";

    private final JdbcTemplate jdbc;
    private final AgentOrchestrator orchestrator;

    public ApprovalService(JdbcTemplate jdbc, AgentOrchestrator orchestrator) {
        this.jdbc = jdbc;
        this.orchestrator = orchestrator;
    }

    public List<ApprovalTaskDto> list(String status) {
        ApprovalStatus filter;
        try {
            filter = status == null || status.isBlank()
                    ? ApprovalStatus.PENDING : ApprovalStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("status must be a valid ApprovalStatus");
        }
        return jdbc.query(SELECT_COLUMNS + "WHERE status = ? ORDER BY created_at DESC LIMIT 100",
                (resultSet, rowNum) -> mapRow(resultSet), filter.name());
    }

    public Optional<ApprovalTaskDto> find(String approvalId) {
        return jdbc.query(SELECT_COLUMNS + "WHERE approval_id = ?",
                (resultSet, rowNum) -> mapRow(resultSet), approvalId).stream().findFirst();
    }

    public ApprovalDecisionResult decide(String approvalId, ApprovalDecisionRequest request) {
        if (request == null || request.decision() == null || request.decision().isBlank()) {
            throw new IllegalArgumentException("decision is required");
        }
        String decision = request.decision().trim().toUpperCase(Locale.ROOT);
        if (!List.of("APPROVE", "MODIFY", "REJECT").contains(decision)) {
            throw new IllegalArgumentException("decision must be APPROVE, MODIFY or REJECT");
        }
        String supervisorId = request.supervisorId() == null ? "" : request.supervisorId().trim();
        if (supervisorId.isBlank()) {
            throw new IllegalArgumentException("supervisorId is required");
        }
        ApprovalTaskDto current = find(approvalId)
                .orElseThrow(() -> new ApprovalNotFoundException("Approval not found: " + approvalId));
        if (current.status() != ApprovalStatus.PENDING) {
            throw new ApprovalConflictException(current);
        }

        int updated;
        ApprovalStatus nextStatus;
        Long approvedAmount = null;
        if ("REJECT".equals(decision)) {
            nextStatus = ApprovalStatus.REJECTED;
            updated = jdbc.update("UPDATE approval_tasks SET status = ?, approved_amount_cents = NULL, "
                            + "supervisor_id = ?, supervisor_comment = ?, decided_at = now() "
                            + "WHERE approval_id = ? AND status = 'PENDING'",
                    nextStatus.name(), supervisorId, request.comment(), approvalId);
        } else {
            if ("APPROVE".equals(decision)) {
                nextStatus = ApprovalStatus.APPROVED;
                approvedAmount = current.requestedAmountCents();
            } else {
                Long requested = request.approvedAmountCents();
                if (requested == null || requested <= 0) {
                    throw new IllegalArgumentException("approvedAmountCents must be positive for MODIFY");
                }
                if (requested > current.requestedAmountCents()) {
                    throw new IllegalArgumentException("approvedAmountCents cannot exceed requestedAmountCents");
                }
                nextStatus = ApprovalStatus.MODIFIED_AND_APPROVED;
                approvedAmount = requested;
            }
            updated = jdbc.update("UPDATE approval_tasks SET status = ?, approved_amount_cents = ?, "
                            + "supervisor_id = ?, supervisor_comment = ?, decided_at = now() "
                            + "WHERE approval_id = ? AND status = 'PENDING'",
                    nextStatus.name(), approvedAmount, supervisorId, request.comment(), approvalId);
        }
        if (updated == 0) {
            ApprovalTaskDto existing = find(approvalId)
                    .orElseThrow(() -> new ApprovalNotFoundException("Approval not found: " + approvalId));
            throw new ApprovalConflictException(existing);
        }
        ApprovalTaskDto decided = find(approvalId)
                .orElseThrow(() -> new ApprovalNotFoundException("Approval not found: " + approvalId));
        String threadId = decided.threadId();
        if (nextStatus == ApprovalStatus.REJECTED) {
            AgentRunResult resumed = orchestrator.resumeRejected(threadId, approvalId, request.comment());
            return new ApprovalDecisionResult(decided, threadId, resumed.status(), resumed.finalAnswer());
        }
        AgentRunResult resumed = orchestrator.resume(threadId, approvalId, approvedAmount);
        return new ApprovalDecisionResult(decided, threadId, resumed.status(), resumed.finalAnswer());
    }

    private ApprovalTaskDto mapRow(ResultSet resultSet) throws SQLException {
        return new ApprovalTaskDto(
                resultSet.getString("approval_id"),
                resultSet.getString("thread_id"),
                resultSet.getString("ticket_id"),
                resultSet.getString("order_id"),
                resultSet.getString("shop_id"),
                resultSet.getLong("requested_amount_cents"),
                resultSet.getObject("approved_amount_cents") == null ? null : resultSet.getLong("approved_amount_cents"),
                resultSet.getString("rule_code"),
                resultSet.getString("reason"),
                ApprovalStatus.valueOf(resultSet.getString("status")),
                resultSet.getString("supervisor_id"),
                resultSet.getString("supervisor_comment"),
                toInstant(resultSet.getTimestamp("created_at")),
                toInstant(resultSet.getTimestamp("decided_at")));
    }

    private Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
