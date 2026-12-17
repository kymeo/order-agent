package com.orderagent.mcp.gateway.db;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class WalletRepository {

    private final JdbcTemplate jdbc;

    public WalletRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void credit(String userId, long amountCents) {
        jdbc.update(
                "INSERT INTO buyer_wallets(user_id, balance_cents, updated_at) VALUES (?, ?, now()) "
                        + "ON CONFLICT (user_id) DO UPDATE SET balance_cents = buyer_wallets.balance_cents "
                        + "+ EXCLUDED.balance_cents, updated_at = now()",
                userId, amountCents);
    }
}
