package com.ome.persistence;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The {@code users} table: self-registered and guest traders. */
public class UserRepository {

    private final JdbcTemplate jdbc;

    public UserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The stored {bcrypt} hash for a username, if registered. */
    public Optional<String> passwordHash(String username) {
        List<String> rows = jdbc.queryForList("SELECT password_hash FROM users WHERE username = ?", String.class, username);
        return rows.stream().findFirst();
    }

    /** @return false if the username is already taken (nothing is changed) */
    public boolean insert(String username, String passwordHash, boolean guest, Instant at) {
        try {
            jdbc.update("INSERT INTO users (username, password_hash, guest, created_at) VALUES (?, ?, ?, ?)",
                    username, passwordHash, guest, OrderRepository.time(at.toEpochMilli()));
            return true;
        } catch (DuplicateKeyException taken) {
            return false;
        }
    }
}
