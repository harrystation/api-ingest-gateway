package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.GeneratedKeys;
import com.harrystation.ingest.common.PageParams;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.token.ApiTokenCodec;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class DataSourceRepository {

    private static final String SELECT_COLUMNS =
        "SELECT id, name, db_type, driver_id, jdbc_url, username, password_cipher, write_policy, "
            + "pool_max, pool_min, max_concurrency, connection_timeout_ms, timezone, enabled, version, "
            + "created_at, updated_at, allowed_operations_json, allow_table_info FROM data_source";

    private static final Map<String, String> SORT_COLUMNS = new LinkedHashMap<>();

    static {
        SORT_COLUMNS.put("id", "id");
        SORT_COLUMNS.put("name", "name");
        SORT_COLUMNS.put("enabled", "enabled");
    }

    private final JdbcTemplate jdbcTemplate;
    private final ApiTokenCodec capabilityCodec;
    private final RowMapper<DataSourceRecord> rowMapper;

    public DataSourceRepository(JdbcTemplate jdbcTemplate, ApiTokenCodec capabilityCodec) {
        this.jdbcTemplate = jdbcTemplate;
        this.capabilityCodec = capabilityCodec;
        this.rowMapper = (rs, rowNum) -> {
            long driverId = rs.getLong("driver_id");
            Long nullableDriverId = rs.wasNull() ? null : driverId;
            Timestamp createdAt = rs.getTimestamp("created_at");
            Timestamp updatedAt = rs.getTimestamp("updated_at");
            return new DataSourceRecord(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("db_type"),
                nullableDriverId,
                rs.getString("jdbc_url"),
                rs.getString("username"),
                rs.getString("password_cipher"),
                WritePolicy.valueOf(rs.getString("write_policy")),
                rs.getInt("pool_max"),
                rs.getInt("pool_min"),
                rs.getInt("max_concurrency"),
                rs.getInt("connection_timeout_ms"),
                rs.getString("timezone"),
                rs.getBoolean("enabled"),
                rs.getLong("version"),
                createdAt == null ? null : createdAt.toInstant(),
                updatedAt == null ? null : updatedAt.toInstant(),
                capabilityCodec.readOperations(rs.getString("allowed_operations_json")),
                rs.getBoolean("allow_table_info"));
        };
    }

    public List<DataSourceRecord> findAll() {
        return jdbcTemplate.query(SELECT_COLUMNS + " ORDER BY name, id", rowMapper);
    }

    public PageResponse<DataSourceRecord> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        String name,
        Long driverId,
        Boolean enabled
    ) {
        PageParams params = PageParams.of(
            page,
            pageSize,
            sort,
            direction,
            SORT_COLUMNS.keySet(),
            "id",
            "asc");
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (name != null && !name.isBlank()) {
            where.append(" AND name LIKE ?");
            args.add("%" + name.trim() + "%");
        }
        if (driverId != null) {
            where.append(" AND driver_id = ?");
            args.add(driverId);
        }
        if (enabled != null) {
            where.append(" AND enabled = ?");
            args.add(enabled);
        }
        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_source" + where,
            Long.class,
            args.toArray());
        String order = params.orderBy(SORT_COLUMNS.get(params.sort()));
        if (!"id".equals(params.sort())) {
            order += ", id " + ("asc".equals(params.direction()) ? "ASC" : "DESC");
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(params.pageSize());
        pageArgs.add(params.offset());
        List<DataSourceRecord> items = jdbcTemplate.query(
            SELECT_COLUMNS + where + " ORDER BY " + order + " LIMIT ? OFFSET ?",
            rowMapper,
            pageArgs.toArray());
        return PageResponse.of(
            items,
            total == null ? 0 : total,
            params.page(),
            params.pageSize());
    }

    public Optional<DataSourceRecord> findById(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ?", rowMapper, id)
            .stream()
            .findFirst();
    }

    public Optional<DataSourceRecord> findByIdForUpdate(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ? FOR UPDATE", rowMapper, id)
            .stream()
            .findFirst();
    }

    public List<DataSourceRecord> findByDriverId(long driverId) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE driver_id = ? ORDER BY id", rowMapper, driverId);
    }

    public long countByDriverId(long driverId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_source WHERE driver_id = ?",
            Long.class,
            driverId);
        return count == null ? 0 : count;
    }

    public long countApiTokenRefs(long id) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM api_token WHERE data_source_id = ?",
            Long.class,
            id);
        return count == null ? 0 : count;
    }

    public long countEndpointTemplateRefs(long id) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM endpoint_template WHERE data_source_id = ?",
            Long.class,
            id);
        return count == null ? 0 : count;
    }

    public long countLegacyApiKeyRefs(long id) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM api_key WHERE data_source_id = ?",
            Long.class,
            id);
        return count == null ? 0 : count;
    }

    public long countGrantRefs(long id) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_source_grant WHERE data_source_id = ?",
            Long.class,
            id);
        return count == null ? 0 : count;
    }

    public long insert(DataSourceRecord record) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO data_source (name, db_type, host, port, db_name, jdbc_url, username, "
                    + "password_cipher, enabled, updated_at, driver_id, write_policy, version, pool_max, "
                    + "pool_min, max_concurrency, connection_timeout_ms, timezone, allowed_operations_json, "
                    + "allow_table_info) "
                    + "VALUES (?, ?, NULL, NULL, NULL, ?, ?, ?, ?, CURRENT_TIMESTAMP, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, record.name());
            ps.setString(2, record.dbType());
            ps.setString(3, record.jdbcUrl());
            ps.setString(4, record.username());
            ps.setString(5, record.passwordCipher() == null ? "" : record.passwordCipher());
            ps.setBoolean(6, record.enabled());
            if (record.driverId() == null) {
                ps.setNull(7, java.sql.Types.BIGINT);
            } else {
                ps.setLong(7, record.driverId());
            }
            ps.setString(8, record.writePolicy().name());
            ps.setLong(9, record.version());
            ps.setInt(10, record.poolMax());
            ps.setInt(11, record.poolMin());
            ps.setInt(12, record.maxConcurrency());
            ps.setInt(13, record.connectionTimeoutMs());
            ps.setString(14, record.timezone());
            ps.setString(15, capabilityCodec.writeOperations(record.allowedOperations()));
            ps.setBoolean(16, record.allowTableInfo());
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public int update(DataSourceRecord record, long expectedVersion) {
        return jdbcTemplate.update(
            "UPDATE data_source SET name = ?, db_type = ?, driver_id = ?, jdbc_url = ?, username = ?, "
                + "password_cipher = ?, write_policy = ?, pool_max = ?, pool_min = ?, max_concurrency = ?, "
                + "connection_timeout_ms = ?, timezone = ?, enabled = ?, allowed_operations_json = ?, "
                + "allow_table_info = ?, version = version + 1, "
                + "updated_at = CURRENT_TIMESTAMP WHERE id = ? AND version = ?",
            record.name(),
            record.dbType(),
            record.driverId(),
            record.jdbcUrl(),
            record.username(),
            record.passwordCipher() == null ? "" : record.passwordCipher(),
            record.writePolicy().name(),
            record.poolMax(),
            record.poolMin(),
            record.maxConcurrency(),
            record.connectionTimeoutMs(),
            record.timezone(),
            record.enabled(),
            capabilityCodec.writeOperations(record.allowedOperations()),
            record.allowTableInfo(),
            record.id(),
            expectedVersion);
    }

    public int deleteById(long id) {
        return jdbcTemplate.update("DELETE FROM data_source WHERE id = ?", id);
    }
}
