package com.harrystation.ingest.driver;

import com.harrystation.ingest.common.GeneratedKeys;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class PluginFileRepository {

    private static final RowMapper<PluginFileRecord> ROW_MAPPER = (rs, rowNum) -> {
        long uploadedBy = rs.getLong("uploaded_by");
        Long nullableUploadedBy = rs.wasNull() ? null : uploadedBy;
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new PluginFileRecord(
            rs.getLong("id"),
            rs.getString("kind"),
            rs.getString("original_name"),
            rs.getString("stored_path"),
            rs.getLong("size_bytes"),
            rs.getString("sha256"),
            nullableUploadedBy,
            rs.getString("status"),
            createdAt == null ? null : createdAt.toInstant());
    };

    private final JdbcTemplate jdbcTemplate;

    public PluginFileRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long insert(
        String kind,
        String originalName,
        String storedPath,
        long sizeBytes,
        String sha256,
        Long uploadedBy
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO plugin_file (kind, original_name, stored_path, size_bytes, sha256, uploaded_by, status) "
                    + "VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE')",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, kind);
            ps.setString(2, originalName);
            ps.setString(3, storedPath);
            ps.setLong(4, sizeBytes);
            ps.setString(5, sha256);
            if (uploadedBy == null) {
                ps.setNull(6, java.sql.Types.BIGINT);
            } else {
                ps.setLong(6, uploadedBy);
            }
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public Optional<PluginFileRecord> findById(long id) {
        return jdbcTemplate.query(
                "SELECT id, kind, original_name, stored_path, size_bytes, sha256, uploaded_by, status, created_at "
                    + "FROM plugin_file WHERE id = ?",
                ROW_MAPPER,
                id)
            .stream()
            .findFirst();
    }

    public int deleteById(long id) {
        return jdbcTemplate.update("DELETE FROM plugin_file WHERE id = ?", id);
    }
}
