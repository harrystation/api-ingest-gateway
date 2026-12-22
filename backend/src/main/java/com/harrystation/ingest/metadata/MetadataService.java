package com.harrystation.ingest.metadata;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class MetadataService {

    private static final String[] TABLE_TYPES = {"TABLE", "BASE TABLE", "VIEW"};
    private static final int MAX_TABLES = 1000;

    private final DataSourceRegistry dataSourceRegistry;

    public MetadataService(DataSourceRegistry dataSourceRegistry) {
        this.dataSourceRegistry = dataSourceRegistry;
    }

    public TableListResponse listTables(long dataSourceId, String requestedCatalog, String requestedSchema) {
        try (Connection connection = dataSourceRegistry.getConnection(dataSourceId)) {
            DatabaseMetaData metaData = connection.getMetaData();
            String catalog = orDefault(requestedCatalog, safeCatalog(connection));
            String schema = orDefault(requestedSchema, safeSchema(connection));
            String escape = safeSearchStringEscape(metaData);
            List<TableMetadata> tables = new ArrayList<>();
            boolean truncated = false;
            try (ResultSet rs = metaData.getTables(
                catalog,
                patternOrNull(schema, escape),
                "%",
                TABLE_TYPES)) {
                while (rs.next()) {
                    if (!matches(catalog, rs.getString("TABLE_CAT"))
                        || !matches(schema, rs.getString("TABLE_SCHEM"))) {
                        continue;
                    }
                    if (tables.size() >= MAX_TABLES) {
                        truncated = true;
                        break;
                    }
                    tables.add(new TableMetadata(
                        rs.getString("TABLE_CAT"),
                        rs.getString("TABLE_SCHEM"),
                        rs.getString("TABLE_NAME"),
                        rs.getString("TABLE_TYPE")));
                }
            }
            tables.sort(Comparator
                .comparing(TableMetadata::schema, Comparator.nullsFirst(String::compareTo))
                .thenComparing(TableMetadata::table, Comparator.nullsFirst(String::compareTo)));
            return new TableListResponse(tables, truncated);
        } catch (ApiException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw JdbcErrors.metadataFailed(ex);
        }
    }

    public ColumnListResponse listColumns(
        long dataSourceId,
        String requestedCatalog,
        String requestedSchema,
        String table
    ) {
        if (table == null || table.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "table 不能为空");
        }
        String requestedTable = table.trim();
        try (Connection connection = dataSourceRegistry.getConnection(dataSourceId)) {
            DatabaseMetaData metaData = connection.getMetaData();
            String catalog = orDefault(requestedCatalog, safeCatalog(connection));
            String schema = orDefault(requestedSchema, safeSchema(connection));
            String escape = safeSearchStringEscape(metaData);
            List<ColumnMetadata> columns = new ArrayList<>();
            try (ResultSet rs = metaData.getColumns(
                catalog,
                patternOrNull(schema, escape),
                patternOrNull(requestedTable, escape),
                "%")) {
                while (rs.next()) {
                    // getColumns schema/table arguments are search patterns.
                    // Always verify the exact catalog/schema/table returned.
                    if (!matches(catalog, rs.getString("TABLE_CAT"))
                        || !matches(schema, rs.getString("TABLE_SCHEM"))
                        || !requestedTable.equals(rs.getString("TABLE_NAME"))) {
                        continue;
                    }
                    columns.add(toColumn(rs));
                }
            }
            columns.sort(Comparator.comparingInt(ColumnMetadata::ordinalPosition));
            return new ColumnListResponse(columns);
        } catch (ApiException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw JdbcErrors.metadataFailed(ex);
        }
    }

    private static ColumnMetadata toColumn(ResultSet rs) throws SQLException {
        int decimalDigits = rs.getInt("DECIMAL_DIGITS");
        Integer nullableDecimalDigits = rs.wasNull() ? null : decimalDigits;
        return new ColumnMetadata(
            rs.getString("COLUMN_NAME"),
            rs.getString("TYPE_NAME"),
            rs.getInt("DATA_TYPE"),
            rs.getInt("COLUMN_SIZE"),
            nullableDecimalDigits,
            "YES".equalsIgnoreCase(rs.getString("IS_NULLABLE")),
            rs.getString("COLUMN_DEF"),
            "YES".equalsIgnoreCase(optionalString(rs, "IS_AUTOINCREMENT")),
            "YES".equalsIgnoreCase(optionalString(rs, "IS_GENERATEDCOLUMN")),
            rs.getInt("ORDINAL_POSITION"));
    }

    private static String optionalString(ResultSet rs, String column) {
        try {
            return rs.getString(column);
        } catch (SQLException ex) {
            return null;
        }
    }

    private static String safeCatalog(Connection connection) {
        try {
            return connection.getCatalog();
        } catch (SQLException ex) {
            return null;
        }
    }

    private static String safeSchema(Connection connection) {
        try {
            return connection.getSchema();
        } catch (SQLException | AbstractMethodError ex) {
            return null;
        }
    }

    private static String safeSearchStringEscape(DatabaseMetaData metaData) {
        try {
            return metaData.getSearchStringEscape();
        } catch (SQLException | AbstractMethodError ex) {
            return null;
        }
    }

    /**
     * JDBC metadata schema/table arguments are search patterns. Escape the
     * pattern characters so a literal underscore in a table name does not
     * match another table (e.g. AI_SCORE must not also return AIXSCORE).
     */
    private static String patternOrNull(String literal, String escape) {
        if (literal == null) {
            return null;
        }
        if (escape == null || escape.length() != 1) {
            // Without a usable escape character, retrieve a broad pattern and
            // rely on exact result filtering so isolation never depends on
            // driver-specific pattern semantics.
            return null;
        }
        char escapeChar = escape.charAt(0);
        StringBuilder escaped = new StringBuilder(literal.length() + 8);
        for (int i = 0; i < literal.length(); i++) {
            char ch = literal.charAt(i);
            if (ch == '_' || ch == '%' || ch == escapeChar) {
                escaped.append(escapeChar);
            }
            escaped.append(ch);
        }
        return escaped.toString();
    }

    private static boolean matches(String expected, String actual) {
        return expected == null || Objects.equals(expected, actual);
    }

    private static String orDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
