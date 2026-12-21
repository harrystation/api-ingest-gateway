package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.GeneratedKeys;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class DataSourceRepository {

    private static final String SELECT_COLUMNS =
        "SELECT id, name, db_type, host, port, db_name, jdbc_url, username, password_cipher, enabled, created_at, updated_at FROM data_source";

    private static final RowMapper<DataSourceRecord> ROW_MAPPER = (rs, rowNum) -> {
        int port = rs.getInt("port");
        Integer nullablePort = rs.wasNull() ? null : port;
        return new DataSourceRecord(
            rs.getLong("id"),
            rs.getString("name"),
            rs.getString("db_type"),
            rs.getString("host"),
            nullablePort,
            rs.getString("db_name"),
            rs.getString("jdbc_url"),
            rs.getString("username"),
            rs.getString("password_cipher"),
            rs.getBoolean("enabled"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
        );
    };

    private final JdbcTemplate jdbcTemplate;

    public DataSourceRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<DataSourceRecord> findAll() {
        return jdbcTemplate.query(SELECT_COLUMNS + " ORDER BY id", ROW_MAPPER);
    }

    public Optional<DataSourceRecord> findById(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ?", ROW_MAPPER, id).stream().findFirst();
    }

    public long insert(DataSourceRecord record) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO data_source (name, db_type, host, port, db_name, jdbc_url, username, password_cipher, enabled, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, record.name());
            ps.setString(2, record.dbType());
            ps.setObject(3, record.host());
            ps.setObject(4, record.port());
            ps.setObject(5, record.dbName());
            ps.setObject(6, record.jdbcUrl());
            ps.setObject(7, record.username());
            ps.setString(8, record.passwordCipher() == null ? "" : record.passwordCipher());
            ps.setBoolean(9, record.enabled());
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public void update(DataSourceRecord record) {
        jdbcTemplate.update(
            "UPDATE data_source SET name = ?, db_type = ?, host = ?, port = ?, db_name = ?, jdbc_url = ?, "
                + "username = ?, password_cipher = ?, enabled = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
            record.name(),
            record.dbType(),
            record.host(),
            record.port(),
            record.dbName(),
            record.jdbcUrl(),
            record.username(),
            record.passwordCipher() == null ? "" : record.passwordCipher(),
            record.enabled(),
            record.id());
    }

    public int deleteById(long id) {
        return jdbcTemplate.update("DELETE FROM data_source WHERE id = ?", id);
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
