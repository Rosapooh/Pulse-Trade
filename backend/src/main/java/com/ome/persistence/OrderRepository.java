package com.ome.persistence;

import com.ome.engine.model.CancelReason;
import com.ome.engine.model.OrderStatus;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.Side;
import com.ome.engine.model.TimeInForce;
import com.ome.store.OrderView;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The {@code orders} table. Writes are idempotent upserts (update, then insert if missing), so
 * replaying the journal over existing rows is safe. Plain UPDATE/INSERT keeps the SQL identical
 * on H2 and PostgreSQL. Only the single projection writer thread calls {@link #upsertAll}.
 */
public class OrderRepository {

    private static final String COLUMNS = "order_id, account_id, symbol, side, order_type, time_in_force, price, "
            + "quantity, filled_quantity, filled_value, status, cancel_reason, created_at, updated_at";

    private static final String UPDATE = """
            UPDATE orders SET filled_quantity = ?, filled_value = ?, status = ?, cancel_reason = ?, updated_at = ?
            WHERE order_id = ?""";

    private static final String INSERT = "INSERT INTO orders (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void upsertAll(Collection<OrderView> views) {
        if (views.isEmpty()) {
            return;
        }
        List<OrderView> list = List.copyOf(views);
        int[] updated = jdbc.batchUpdate(UPDATE, list.stream().map(v -> new Object[]{
                v.filledQuantity(), v.filledValue(), v.status().name(),
                v.cancelReason() == null ? null : v.cancelReason().name(), time(v.updatedAt()), v.orderId()
        }).toList());

        List<Object[]> inserts = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (updated[i] == 0) {
                OrderView v = list.get(i);
                inserts.add(new Object[]{v.orderId(), v.accountId(), v.symbol(), v.side().name(), v.type().name(),
                        v.timeInForce().name(), v.price(), v.quantity(), v.filledQuantity(), v.filledValue(),
                        v.status().name(), v.cancelReason() == null ? null : v.cancelReason().name(),
                        time(v.createdAt()), time(v.updatedAt())});
            }
        }
        if (!inserts.isEmpty()) {
            jdbc.batchUpdate(INSERT, inserts);
        }
    }

    public Optional<OrderView> findById(long orderId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE order_id = ?", OrderRepository::map, orderId)
                .stream().findFirst();
    }

    /** An account's orders, newest first, optionally for one symbol. */
    public List<OrderView> findByAccount(String accountId, String symbol, int limit) {
        if (symbol == null) {
            return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE account_id = ? ORDER BY order_id DESC LIMIT ?",
                    OrderRepository::map, accountId, limit);
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE account_id = ? AND symbol = ? ORDER BY order_id DESC LIMIT ?",
                OrderRepository::map, accountId, symbol, limit);
    }

    public long count() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM orders", Long.class);
        return n == null ? 0 : n;
    }

    static OffsetDateTime time(long epochMillis) {
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC);
    }

    static long millis(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant().toEpochMilli();
    }

    private static OrderView map(ResultSet rs, int row) throws SQLException {
        String reason = rs.getString("cancel_reason");
        return new OrderView(
                rs.getLong("order_id"), rs.getString("account_id"), rs.getString("symbol"),
                Side.valueOf(rs.getString("side")), OrderType.valueOf(rs.getString("order_type")),
                TimeInForce.valueOf(rs.getString("time_in_force")),
                rs.getLong("price"), rs.getLong("quantity"), rs.getLong("filled_quantity"), rs.getLong("filled_value"),
                OrderStatus.valueOf(rs.getString("status")), reason == null ? null : CancelReason.valueOf(reason),
                millis(rs, "created_at"), millis(rs, "updated_at"));
    }
}
