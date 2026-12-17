package com.orderagent.mcp.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class BizSchemaMigrationTest {

    private static final String JDBC_URL = envOrDefault(
            "ORDER_AGENT_TEST_DB_URL", "jdbc:postgresql://localhost:5432/order_agent_test");
    private static final String DB_USER = envOrDefault("POSTGRES_USER", "order_agent");
    private static final String DB_PASSWORD = envOrDefault("POSTGRES_PASSWORD", "order_agent_dev");
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2026, 12, 16);

    @BeforeAll
    static void migrateFreshTestDatabase() {
        String database = JDBC_URL.substring(JDBC_URL.lastIndexOf('/') + 1);
        if (!database.toLowerCase().contains("test")) {
            throw new IllegalStateException("Refusing to clean non-test database: " + database);
        }
        Flyway flyway = Flyway.configure()
                .dataSource(JDBC_URL, DB_USER, DB_PASSWORD)
                .locations("classpath:db/migration/biz")
                .table("flyway_history_biz")
                .baselineOnMigrate(true)
                .cleanDisabled(false)
                .load();
        flyway.clean();
        flyway.migrate();
    }

    @Test
    void migrationCreatesAllContractTablesAndRecordsHistory() throws Exception {
        List<String> tables = queryColumn(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY table_name",
                "table_name");
        assertThat(tables).contains(
                "orders", "refund_records", "tool_execution_ledger", "payment_transactions",
                "buyer_wallets", "after_sales_tickets", "approval_tasks", "refund_callback_dlq",
                "shop_policy_rules", "flyway_history_biz");

        Integer applied = queryInt("SELECT count(*) FROM flyway_history_biz WHERE success = true");
        assertThat(applied).isEqualTo(2);
        Integer failed = queryInt("SELECT count(*) FROM flyway_history_biz WHERE success = false");
        assertThat(failed).isZero();
    }

    @Test
    void schemaRejectsInvalidMoneyStateAndUniquenessViolations() throws Exception {
        // orders: paid > 0
        assertThat(sqlStateOf("INSERT INTO orders(order_id, shop_id, user_id, item_name, category, paid_amount_cents, "
                + "refunded_amount_cents, status, order_date, shipping_address) "
                + "VALUES ('T-X1', 'SHOP_A', 'U-X', 'item', 'APPAREL', 0, 0, 'PAID', DATE '2026-12-01', 'addr')"))
                .isEqualTo("23514");
        // orders: 0 <= refunded <= paid
        assertThat(sqlStateOf("INSERT INTO orders(order_id, shop_id, user_id, item_name, category, paid_amount_cents, "
                + "refunded_amount_cents, status, order_date, shipping_address) "
                + "VALUES ('T-X2', 'SHOP_A', 'U-X', 'item', 'APPAREL', 1000, 1001, 'PAID', DATE '2026-12-01', 'addr')"))
                .isEqualTo("23514");
        // orders: status domain
        assertThat(sqlStateOf("INSERT INTO orders(order_id, shop_id, user_id, item_name, category, paid_amount_cents, "
                + "refunded_amount_cents, status, order_date, shipping_address) "
                + "VALUES ('T-X3', 'SHOP_A', 'U-X', 'item', 'APPAREL', 1000, 0, 'BOGUS', DATE '2026-12-01', 'addr')"))
                .isEqualTo("23514");
        // tool_execution_ledger: status domain
        assertThat(sqlStateOf("INSERT INTO tool_execution_ledger(operation_id, ticket_id, order_id, action, status, request_json) "
                + "VALUES ('op-x1', 'TK-X', 'ORD-A-001', 'submit_refund', 'BOGUS', '{}'::jsonb)"))
                .isEqualTo("23514");
        // buyer_wallets: non-negative balance
        assertThat(sqlStateOf("INSERT INTO buyer_wallets(user_id, balance_cents) VALUES ('U-X', -1)"))
                .isEqualTo("23514");
        // approval_tasks: approved amount cannot exceed requested
        assertThat(sqlStateOf("INSERT INTO approval_tasks(approval_id, thread_id, ticket_id, order_id, shop_id, "
                + "requested_amount_cents, approved_amount_cents, rule_code, reason, status) "
                + "VALUES ('AP-X', 'th-1', 'TK-X', 'ORD-A-001', 'SHOP_A', 1000, 1001, 'HITL', 'r', 'PENDING')"))
                .isEqualTo("23514");

        // refund_records.operation_id is UNIQUE
        exec("INSERT INTO refund_records(refund_id, operation_id, ticket_id, order_id, amount_cents, status, "
                + "prev_order_status, rule_code, reason) VALUES ('RF-X1', 'op-dup', 'TK-X', 'ORD-A-001', 100, "
                + "'PENDING_APPROVAL', 'DELIVERED', 'R', 'r')");
        assertThat(sqlStateOf("INSERT INTO refund_records(refund_id, operation_id, ticket_id, order_id, amount_cents, "
                + "status, prev_order_status, rule_code, reason) VALUES ('RF-X2', 'op-dup', 'TK-X', 'ORD-A-001', 100, "
                + "'PENDING_APPROVAL', 'DELIVERED', 'R', 'r')"))
                .isEqualTo("23505");

        // payment_transactions: refund_id and operation_id are BOTH UNIQUE (real "扣款流水" = 1)
        exec("INSERT INTO refund_records(refund_id, operation_id, ticket_id, order_id, amount_cents, status, "
                + "prev_order_status, rule_code, reason) VALUES ('RF-X3', 'op-other', 'TK-X', 'ORD-A-001', 100, "
                + "'PENDING_APPROVAL', 'DELIVERED', 'R', 'r')");
        exec("INSERT INTO payment_transactions(txn_id, refund_id, operation_id, amount_cents, status, attempts) "
                + "VALUES ('TX-X1', 'RF-X1', 'op-tx-1', 100, 'PENDING', 0)");
        assertThat(sqlStateOf("INSERT INTO payment_transactions(txn_id, refund_id, operation_id, amount_cents, status, attempts) "
                + "VALUES ('TX-X2', 'RF-X1', 'op-tx-2', 100, 'PENDING', 0)"))
                .isEqualTo("23505");
        assertThat(sqlStateOf("INSERT INTO payment_transactions(txn_id, refund_id, operation_id, amount_cents, status, attempts) "
                + "VALUES ('TX-X3', 'RF-X3', 'op-tx-1', 100, 'PENDING', 0)"))
                .isEqualTo("23505");
    }

    @Test
    void seedProvidesAtLeastTwentyOrdersPerShopWithFullVariationCoverage() throws Exception {
        Map<String, Integer> perShop = new LinkedHashMap<>();
        for (Map<String, Object> row : queryRows(
                "SELECT shop_id, count(*) AS cnt FROM orders GROUP BY shop_id ORDER BY shop_id")) {
            perShop.put((String) row.get("shop_id"), ((Number) row.get("cnt")).intValue());
        }
        assertThat(perShop).containsKeys("SHOP_A", "SHOP_B", "SHOP_C");
        assertThat(perShop.values()).allSatisfy(count -> assertThat(count).isGreaterThanOrEqualTo(20));

        // Each shop covers PAID / SHIPPED / DELIVERED and all three refund amount tiers.
        for (String shop : List.of("SHOP_A", "SHOP_B", "SHOP_C")) {
            for (String status : List.of("PAID", "SHIPPED", "DELIVERED")) {
                assertThat(queryInt("SELECT count(*) FROM orders WHERE shop_id = '" + shop + "' AND status = '" + status + "'"))
                        .as(shop + " status " + status).isPositive();
            }
            assertThat(queryInt("SELECT count(*) FROM orders WHERE shop_id = '" + shop + "' AND paid_amount_cents <= 5000 AND status IN ('PAID','DELIVERED')"))
                    .as(shop + " fast tier").isPositive();
            assertThat(queryInt("SELECT count(*) FROM orders WHERE shop_id = '" + shop + "' AND status IN ('PAID','DELIVERED') AND paid_amount_cents BETWEEN 5001 AND 20000"))
                    .as(shop + " audited tier").isPositive();
            assertThat(queryInt("SELECT count(*) FROM orders WHERE shop_id = '" + shop + "' AND paid_amount_cents > 20000 AND status IN ('PAID','DELIVERED')"))
                    .as(shop + " hitl tier").isPositive();
            assertThat(queryInt("SELECT count(*) FROM orders WHERE shop_id = '" + shop + "' AND vip_member = true"))
                    .as(shop + " vip").isPositive();
            assertThat(queryInt("SELECT count(*) FROM orders WHERE shop_id = '" + shop + "' AND high_risk_flag = true"))
                    .as(shop + " high risk").isPositive();
            assertThat(queryInt("SELECT count(*) FROM orders WHERE shop_id = '" + shop + "' AND opened_package = true"))
                    .as(shop + " opened").isPositive();
            assertThat(queryInt("SELECT count(*) FROM orders WHERE shop_id = '" + shop + "' AND refunded_amount_cents > 0 AND status = 'PARTIAL_REFUNDED'"))
                    .as(shop + " partial refunded").isPositive();
        }
    }

    @Test
    void seedCoversOverdueWithinHardMaxAndBeyondHardMaxUnderEffectivePolicyVersion() throws Exception {
        String effectiveJoin = "FROM orders o JOIN shop_policy_rules r ON r.shop_id = o.shop_id "
                + "AND o.order_date >= r.effective_date AND (r.expiry_date IS NULL OR o.order_date < r.expiry_date) "
                + "WHERE o.status = 'DELIVERED' AND o.delivered_date IS NOT NULL ";
        String standardLimit = "(CASE WHEN o.vip_member THEN r.vip_return_days ELSE r.standard_return_days END) ";
        String days = "(DATE '2026-12-16' - o.delivered_date) ";

        for (String shop : List.of("SHOP_A", "SHOP_B", "SHOP_C")) {
            assertThat(queryInt("SELECT count(*) " + effectiveJoin + "AND o.shop_id = '" + shop + "' AND "
                    + days + "> " + standardLimit + "AND " + days + "<= r.hard_max_days"))
                    .as(shop + " overdue within hard max").isPositive();
            assertThat(queryInt("SELECT count(*) " + effectiveJoin + "AND o.shop_id = '" + shop + "' AND "
                    + days + "> r.hard_max_days"))
                    .as(shop + " beyond hard max").isPositive();
        }
    }

    @Test
    void seedOrdersAllFallInsideExactlyOneEffectivePolicyWindow() throws Exception {
        assertThat(queryInt("SELECT count(*) FROM orders o WHERE NOT EXISTS ("
                + "SELECT 1 FROM shop_policy_rules r WHERE r.shop_id = o.shop_id AND o.order_date >= r.effective_date "
                + "AND (r.expiry_date IS NULL OR o.order_date < r.expiry_date))"))
                .isZero();

        // Every shop has orders from BOTH of its policy versions so pre-filtering can be exercised.
        for (String shop : List.of("SHOP_A", "SHOP_B", "SHOP_C")) {
            assertThat(queryInt("SELECT count(DISTINCT r.policy_version) FROM orders o JOIN shop_policy_rules r "
                    + "ON r.shop_id = o.shop_id AND o.order_date >= r.effective_date "
                    + "AND (r.expiry_date IS NULL OR o.order_date < r.expiry_date) WHERE o.shop_id = '" + shop + "'"))
                    .as(shop + " policy versions covered").isEqualTo(2);
        }
    }

    @Test
    void shopPolicyRulesMatchContractMatrixExactly() throws Exception {
        Set<String> expected = new LinkedHashSet<>(List.of(
                "SHOP_A|A-2025|2025-01-01|2026-10-01|7|15|30|[CUSTOMIZED, INTIMATE_APPAREL]|[]",
                "SHOP_A|A-2026Q4|2026-10-01|NULL|15|30|45|[CUSTOMIZED, INTIMATE_APPAREL]|[]",
                "SHOP_B|B-2025|2025-01-01|2026-07-01|7|15|30|[CUSTOMIZED, VIRTUAL_DIGITAL]|[]",
                "SHOP_B|B-2026H2|2026-07-01|NULL|7|15|30|[CUSTOMIZED, GIFT_CARD, VIRTUAL_DIGITAL]|[SOFTWARE]",
                "SHOP_C|C-2025|2025-01-01|2026-09-01|7|15|30|[FRESH_FOOD]|[COSMETICS, PERSONAL_CARE]",
                "SHOP_C|C-2026Q4|2026-09-01|NULL|7|10|20|[FRESH_FOOD, INTIMATE_APPAREL]|[COSMETICS, PERSONAL_CARE]"
        ));
        Set<String> actual = new LinkedHashSet<>();
        for (Map<String, Object> row : queryRows(
                "SELECT shop_id, policy_version, effective_date, expiry_date, standard_return_days, vip_return_days, "
                        + "hard_max_days, fast_auto_max_cents, audited_auto_max_cents, non_returnable_categories, "
                        + "opened_non_returnable_categories FROM shop_policy_rules ORDER BY shop_id, effective_date")) {
            assertThat(((Number) row.get("fast_auto_max_cents")).longValue()).isEqualTo(5000L);
            assertThat(((Number) row.get("audited_auto_max_cents")).longValue()).isEqualTo(20000L);
            actual.add(String.join("|",
                    (String) row.get("shop_id"),
                    (String) row.get("policy_version"),
                    String.valueOf(row.get("effective_date")),
                    row.get("expiry_date") == null ? "NULL" : String.valueOf(row.get("expiry_date")),
                    String.valueOf(((Number) row.get("standard_return_days")).intValue()),
                    String.valueOf(((Number) row.get("vip_return_days")).intValue()),
                    String.valueOf(((Number) row.get("hard_max_days")).intValue()),
                    sortedArrayLiteral(row.get("non_returnable_categories")),
                    sortedArrayLiteral(row.get("opened_non_returnable_categories"))));
        }
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void seedProvidesTicketsAndZeroBalanceWalletsForEveryOrderUser() throws Exception {
        Set<String> users = new LinkedHashSet<>(queryColumn("SELECT DISTINCT user_id FROM orders ORDER BY user_id", "user_id"));
        List<String> walletUsers = queryColumn("SELECT user_id FROM buyer_wallets ORDER BY user_id", "user_id");
        assertThat(walletUsers).containsExactlyElementsOf(users);
        assertThat(queryInt("SELECT count(*) FROM buyer_wallets WHERE balance_cents <> 0")).isZero();
        assertThat(queryInt("SELECT count(*) FROM after_sales_tickets")).isGreaterThanOrEqualTo(3);
    }

    private static String sortedArrayLiteral(Object value) {
        if (value == null) {
            return "[]";
        }
        if (value instanceof Object[] array) {
            List<String> items = new ArrayList<>();
            for (Object element : array) {
                items.add(String.valueOf(element));
            }
            items.sort(String::compareTo);
            return "[" + String.join(", ", items) + "]";
        }
        String text = value.toString().trim();
        if (text.startsWith("{") && text.endsWith("}")) {
            text = text.substring(1, text.length() - 1);
        }
        List<String> items = new ArrayList<>();
        for (String item : text.split(",")) {
            String cleaned = item.replace("\"", "").trim();
            if (!cleaned.isEmpty()) {
                items.add(cleaned);
            }
        }
        items.sort(String::compareTo);
        return "[" + String.join(", ", items) + "]";
    }

    private static String sqlStateOf(String sql) {
        try {
            exec(sql);
            return null;
        } catch (SQLException e) {
            return e.getSQLState();
        }
    }

    private static void exec(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(JDBC_URL, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int queryInt(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(JDBC_URL, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static List<String> queryColumn(String sql, String column) throws Exception {
        List<String> values = new ArrayList<>();
        for (Map<String, Object> row : queryRows(sql)) {
            values.add(String.valueOf(row.get(column)));
        }
        return values;
    }

    private static List<Map<String, Object>> queryRows(String sql) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(JDBC_URL, DB_USER, DB_PASSWORD);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            int columns = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= columns; i++) {
                    Object value = rs.getObject(i);
                    if (value instanceof java.sql.Array array) {
                        value = array.getArray();
                    }
                    row.put(rs.getMetaData().getColumnLabel(i), value);
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static String envOrDefault(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
