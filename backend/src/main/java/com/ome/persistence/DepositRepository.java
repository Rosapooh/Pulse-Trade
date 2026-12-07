package com.ome.persistence;

import com.ome.account.AccountLedger;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** The {@code deposits} table: virtual funds added to accounts. Rows are never changed or removed. */
public class DepositRepository {

    private final JdbcTemplate jdbc;

    public DepositRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String accountId, String asset, BigDecimal amount, Instant at) {
        jdbc.update("INSERT INTO deposits (account_id, asset, amount, created_at) VALUES (?, ?, ?, ?)",
                accountId, asset, amount, OrderRepository.time(at.toEpochMilli()));
    }

    /** Every deposit, oldest first, to rebuild balances at startup. */
    public List<AccountLedger.Deposit> all() {
        return jdbc.query("SELECT account_id, asset, amount FROM deposits ORDER BY deposit_id",
                (rs, i) -> new AccountLedger.Deposit(rs.getString("account_id"), rs.getString("asset"),
                        rs.getBigDecimal("amount")));
    }
}
