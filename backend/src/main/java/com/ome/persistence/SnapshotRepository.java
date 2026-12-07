package com.ome.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ome.recovery.EngineSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.Optional;

/** The {@code book_snapshots} table: engine snapshots stored as JSON. */
public class SnapshotRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public SnapshotRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Saves a snapshot and deletes older ones beyond {@code keep} for the symbol. */
    public void save(EngineSnapshot snapshot, int keep) {
        String payload;
        try {
            payload = json.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize snapshot for " + snapshot.symbol(), e);
        }
        jdbc.update("INSERT INTO book_snapshots (symbol, seq, created_at, payload) VALUES (?, ?, ?, ?)",
                snapshot.symbol(), snapshot.sequence(), OrderRepository.time(Instant.now().toEpochMilli()), payload);
        jdbc.update("""
                DELETE FROM book_snapshots WHERE symbol = ? AND seq NOT IN
                  (SELECT seq FROM (SELECT seq FROM book_snapshots WHERE symbol = ? ORDER BY seq DESC LIMIT ?) AS keep_rows)""",
                snapshot.symbol(), snapshot.symbol(), keep);
    }

    public Optional<EngineSnapshot> latest(String symbol) {
        return jdbc.query("SELECT payload FROM book_snapshots WHERE symbol = ? ORDER BY seq DESC LIMIT 1",
                        (rs, row) -> rs.getString("payload"), symbol)
                .stream().findFirst()
                .map(this::parse);
    }

    public int count(String symbol) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM book_snapshots WHERE symbol = ?", Integer.class, symbol);
        return n == null ? 0 : n;
    }

    private EngineSnapshot parse(String payload) {
        try {
            return json.readValue(payload, EngineSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt snapshot payload", e);
        }
    }
}
