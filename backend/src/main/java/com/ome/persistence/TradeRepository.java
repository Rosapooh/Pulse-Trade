package com.ome.persistence;

import com.ome.account.AccountLedger;
import com.ome.engine.model.Side;
import com.ome.engine.model.Trade;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** The {@code trades} table. Trades are immutable: inserting an existing (symbol, trade_id) is a no-op. */
public class TradeRepository {

    private static final String EXISTS_UPDATE = "UPDATE trades SET quantity = quantity WHERE symbol = ? AND trade_id = ?";
    private static final String INSERT = """
            INSERT INTO trades (symbol, trade_id, price, quantity, maker_order_id, taker_order_id, taker_side, executed_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""";

    private final JdbcTemplate jdbc;

    public TradeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertMissing(Collection<Trade> trades) {
        if (trades.isEmpty()) {
            return;
        }
        List<Trade> list = List.copyOf(trades);
        int[] existing = jdbc.batchUpdate(EXISTS_UPDATE,
                list.stream().map(t -> new Object[]{t.symbol(), t.tradeId()}).toList());
        List<Object[]> inserts = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (existing[i] == 0) {
                Trade t = list.get(i);
                inserts.add(new Object[]{t.symbol(), t.tradeId(), t.price(), t.quantity(), t.makerOrderId(),
                        t.takerOrderId(), t.takerSide().name(), OrderRepository.time(t.timestamp())});
            }
        }
        if (!inserts.isEmpty()) {
            jdbc.batchUpdate(INSERT, inserts);
        }
    }

    /** Most recent trades for a symbol, newest first. */
    public List<Trade> recent(String symbol, int limit) {
        return jdbc.query("""
                SELECT symbol, trade_id, price, quantity, maker_order_id, taker_order_id, taker_side, executed_at
                FROM trades WHERE symbol = ? ORDER BY trade_id DESC LIMIT ?""", TradeRepository::map, symbol, limit);
    }

    /** Every trade with both sides' accounts, to rebuild account balances at startup. */
    public List<AccountLedger.Settlement> settlements() {
        return jdbc.query("""
                SELECT t.symbol, t.price, t.quantity, m.account_id AS maker_account, m.side AS maker_side,
                       k.account_id AS taker_account
                FROM trades t
                JOIN orders m ON m.order_id = t.maker_order_id
                JOIN orders k ON k.order_id = t.taker_order_id
                ORDER BY t.symbol, t.trade_id""",
                (rs, row) -> new AccountLedger.Settlement(rs.getString("symbol"), rs.getLong("price"),
                        rs.getLong("quantity"), rs.getString("maker_account"), Side.valueOf(rs.getString("maker_side")),
                        rs.getString("taker_account")));
    }

    public long count() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM trades", Long.class);
        return n == null ? 0 : n;
    }

    private static Trade map(ResultSet rs, int row) throws SQLException {
        return new Trade(rs.getLong("trade_id"), rs.getString("symbol"), rs.getLong("price"), rs.getLong("quantity"),
                rs.getLong("maker_order_id"), rs.getLong("taker_order_id"), Side.valueOf(rs.getString("taker_side")),
                OrderRepository.millis(rs, "executed_at"));
    }
}
