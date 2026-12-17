package com.orderagent.mcp.gateway.db;

import com.orderagent.common.policy.PolicyRuleConfig;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Repository
public class PolicyRuleRepository {

    private final JdbcTemplate jdbc;

    public PolicyRuleRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Selects the policy version effective on the ORDER date (never the current date).
     */
    public Optional<PolicyRuleView> findEffectiveOn(String shopId, LocalDate orderDate) {
        List<PolicyRuleView> rows = jdbc.query(
                "SELECT policy_version, effective_date, expiry_date, standard_return_days, vip_return_days, "
                        + "hard_max_days, fast_auto_max_cents, audited_auto_max_cents, non_returnable_categories, "
                        + "opened_non_returnable_categories FROM shop_policy_rules "
                        + "WHERE shop_id = ? AND effective_date <= ? AND (expiry_date IS NULL OR expiry_date > ?) "
                        + "ORDER BY effective_date DESC LIMIT 1",
                this::mapView, shopId, orderDate, orderDate);
        return rows.stream().findFirst();
    }

    public Optional<PolicyRuleConfig> findConfigEffectiveOn(String shopId, LocalDate orderDate) {
        return findEffectiveOn(shopId, orderDate).map(PolicyRuleView::config);
    }

    private PolicyRuleView mapView(ResultSet rs, int rowNum) throws SQLException {
        PolicyRuleConfig config = new PolicyRuleConfig(
                rs.getLong("fast_auto_max_cents"),
                rs.getLong("audited_auto_max_cents"),
                rs.getInt("standard_return_days"),
                rs.getInt("vip_return_days"),
                rs.getInt("hard_max_days"),
                readTextArray(rs, "non_returnable_categories"),
                readTextArray(rs, "opened_non_returnable_categories"));
        return new PolicyRuleView(
                rs.getString("policy_version"),
                rs.getObject("effective_date", LocalDate.class),
                rs.getObject("expiry_date", LocalDate.class),
                config);
    }

    private Set<String> readTextArray(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        if (array == null) {
            return Set.of();
        }
        Object[] values = (Object[]) array.getArray();
        Set<String> result = new HashSet<>();
        for (Object value : values) {
            result.add(String.valueOf(value));
        }
        return Set.copyOf(result);
    }
}
