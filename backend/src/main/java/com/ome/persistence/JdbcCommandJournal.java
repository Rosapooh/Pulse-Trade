package com.ome.persistence;

import com.ome.engine.model.Order;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.sequencer.CommandJournal;
import com.ome.sequencer.OrderCommand;
import com.ome.sequencer.SequencedCommand;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * {@link CommandJournal} backed by the {@code command_journal} table.
 *
 * <p>{@code append} runs on the engine thread as a single auto-committed INSERT, so a command
 * is durable before it touches the book. That costs one database round trip per command; batching
 * several commands into one commit ("group commit") is the next step if throughput requires it.
 *
 * <p>The primary key (symbol, seq) also guards against two processes writing the same history.
 */
public class JdbcCommandJournal implements CommandJournal {

    private static final String INSERT = """
            INSERT INTO command_journal
              (symbol, seq, ts, command_type, order_id, account_id, side, order_type, time_in_force, price, quantity, order_ts)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";

    private static final String SELECT_AFTER = """
            SELECT symbol, seq, ts, command_type, order_id, account_id, side, order_type, time_in_force, price, quantity, order_ts
            FROM command_journal WHERE symbol = ? AND seq > ? ORDER BY seq LIMIT ?""";

    private final JdbcTemplate jdbc;

    public JdbcCommandJournal(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(SequencedCommand c) {
        switch (c.command()) {
            case OrderCommand.Place p -> {
                Order o = p.order();
                jdbc.update(INSERT, o.symbol(), c.sequence(), c.timestamp(), "PLACE", o.orderId(), o.accountId(),
                        o.side().name(), o.type().name(), o.timeInForce().name(), o.price(), o.quantity(), o.timestamp());
            }
            case OrderCommand.Cancel x -> jdbc.update(INSERT, x.symbol(), c.sequence(), c.timestamp(), "CANCEL",
                    x.orderId(), null, null, null, null, null, null, null);
        }
    }

    /** Up to {@code limit} commands for a symbol with sequence &gt; {@code afterSeq}, in order. */
    public List<SequencedCommand> readAfter(String symbol, long afterSeq, int limit) {
        return jdbc.query(SELECT_AFTER, JdbcCommandJournal::map, symbol, afterSeq, limit);
    }

    /** Highest order id ever journaled, so new order ids never collide with old ones. */
    public long maxOrderId() {
        Long max = jdbc.queryForObject("SELECT MAX(order_id) FROM command_journal WHERE command_type = 'PLACE'", Long.class);
        return max == null ? 0 : max;
    }

    public long lastSequence(String symbol) {
        Long max = jdbc.queryForObject("SELECT MAX(seq) FROM command_journal WHERE symbol = ?", Long.class, symbol);
        return max == null ? 0 : max;
    }

    private static SequencedCommand map(ResultSet rs, int row) throws SQLException {
        String symbol = rs.getString("symbol");
        long orderId = rs.getLong("order_id");
        OrderCommand command;
        if ("CANCEL".equals(rs.getString("command_type"))) {
            command = new OrderCommand.Cancel(symbol, orderId);
        } else {
            String account = rs.getString("account_id");
            Side side = Side.valueOf(rs.getString("side"));
            OrderType type = OrderType.valueOf(rs.getString("order_type"));
            TimeInForce tif = TimeInForce.valueOf(rs.getString("time_in_force"));
            long qty = rs.getLong("quantity");
            long orderTs = rs.getLong("order_ts");
            Order order = type == OrderType.MARKET
                    ? Order.market(orderId, account, symbol, side, qty, tif, orderTs)
                    : Order.limit(orderId, account, symbol, side, rs.getLong("price"), qty, tif, orderTs);
            command = new OrderCommand.Place(order);
        }
        return new SequencedCommand(rs.getLong("seq"), rs.getLong("ts"), command);
    }
}
