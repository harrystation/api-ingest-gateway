package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.metadata.ColumnMetadata;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Resolves request and token table identities to the same real database object
 * using JDBC metadata. The returned actual identifiers, never the request
 * strings, are used for SQL generation.
 */
@Service
public class PhysicalTableResolver {

    private static final String[] TABLE_TYPES = {"TABLE", "BASE TABLE", "VIEW"};
    private static final String SIMPLE_IDENTIFIER = "[A-Za-z_][A-Za-z0-9_]*";

    public ResolvedTable resolveAuthorized(
        Connection connection,
        DataSourceRecord dataSource,
        List<TableIdentity> allowedTables,
        TableIdentity requested,
        String unauthorizedMessage,
        boolean notFoundAsBadRequest
    ) {
        return resolveAuthorized(
            connection,
            dataSource,
            allowedTables,
            null,
            requested,
            unauthorizedMessage,
            notFoundAsBadRequest);
    }

    public ResolvedTable resolveAuthorized(
        Connection connection,
        DataSourceRecord dataSource,
        List<TableIdentity> tokenAllowedTables,
        List<TableIdentity> grantAllowedTables,
        TableIdentity requested,
        String unauthorizedMessage,
        boolean notFoundAsBadRequest
    ) {
        return resolveAuthorizedTable(
            connection,
            dataSource,
            tokenAllowedTables,
            grantAllowedTables,
            requested,
            unauthorizedMessage,
            notFoundAsBadRequest).table();
    }

    public AuthorizedTableResolution resolveForTableInfo(
        Connection connection,
        DataSourceRecord dataSource,
        List<TableIdentity> tokenAllowedTables,
        List<TableIdentity> grantAllowedTables,
        TableIdentity requested,
        String unauthorizedMessage,
        boolean notFoundAsBadRequest
    ) {
        return resolveAuthorizedTable(
            connection,
            dataSource,
            tokenAllowedTables,
            grantAllowedTables,
            requested,
            unauthorizedMessage,
            notFoundAsBadRequest);
    }

    private AuthorizedTableResolution resolveAuthorizedTable(
        Connection connection,
        DataSourceRecord dataSource,
        List<TableIdentity> tokenAllowedTables,
        List<TableIdentity> grantAllowedTables,
        TableIdentity requested,
        String unauthorizedMessage,
        boolean notFoundAsBadRequest
    ) {
        try {
            MetadataSnapshot snapshot = MetadataSnapshot.load(connection);
            TableRef requestedRef = snapshot.resolve(requested, true);
            if (requestedRef == null) {
                if (notFoundAsBadRequest) {
                    throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "目标表不存在: " + requested.table());
                }
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", unauthorizedMessage);
            }
            if (!snapshot.authorized(tokenAllowedTables, requestedRef)
                || (grantAllowedTables != null && !snapshot.authorized(grantAllowedTables, requestedRef))) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", unauthorizedMessage);
            }
            ResolvedTable table = loadTable(connection, snapshot, requestedRef, dataSource);
            return new AuthorizedTableResolution(
                table,
                effectiveTables(snapshot, tokenAllowedTables, grantAllowedTables));
        } catch (ApiException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw JdbcErrors.metadataFailed(ex);
        }
    }

    private static List<TableIdentity> effectiveTables(
        MetadataSnapshot snapshot,
        List<TableIdentity> tokenAllowedTables,
        List<TableIdentity> grantAllowedTables
    ) {
        if (tokenAllowedTables == null) {
            return List.of();
        }
        Map<PhysicalTableKey, TableIdentity> effective = new LinkedHashMap<>();
        for (TableIdentity allowed : tokenAllowedTables) {
            TableRef resolved = snapshot.resolve(allowed, false);
            if (resolved == null) {
                continue;
            }
            if (grantAllowedTables != null && !snapshot.authorized(grantAllowedTables, resolved)) {
                continue;
            }
            effective.putIfAbsent(
                resolved.key(),
                new TableIdentity(resolved.catalog, resolved.schema, resolved.table));
        }
        return effective.values().stream()
            .sorted(Comparator
                .comparing(TableIdentity::catalog, Comparator.nullsFirst(String::compareTo))
                .thenComparing(TableIdentity::schema, Comparator.nullsFirst(String::compareTo))
                .thenComparing(TableIdentity::table, Comparator.nullsFirst(String::compareTo)))
            .toList();
    }

    private ResolvedTable loadTable(
        Connection connection,
        MetadataSnapshot snapshot,
        TableRef table,
        DataSourceRecord dataSource
    ) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        List<ColumnMetadata> columns = loadColumns(metaData, table);
        if (columns.isEmpty()) {
            throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "METADATA_READ_FAILED",
                "无法读取目标表结构");
        }

        String quote = identifierQuote(metaData);
        if (quote.isEmpty()) {
            requireSimple(table.catalog);
            requireSimple(table.schema);
            requireSimple(table.table);
            for (ColumnMetadata column : columns) {
                requireSimple(column.columnName());
            }
        }
        String qualifiedTableSql = qualifiedTableSql(table, quote, dataSource.dbType());
        return new ResolvedTable(
            table.catalog,
            table.schema,
            table.table,
            table.type,
            qualifiedTableSql,
            quote,
            snapshot.mode,
            columns,
            loadPrimaryKeys(metaData, table));
    }

    private Set<String> loadPrimaryKeys(DatabaseMetaData metaData, TableRef table) throws SQLException {
        java.util.SortedMap<Integer, String> primaryKeys = new java.util.TreeMap<>();
        try (ResultSet rs = metaData.getPrimaryKeys(table.catalog, table.schema, table.table)) {
            while (rs.next()) {
                if (Objects.equals(table.catalog, rs.getString("TABLE_CAT"))
                    && Objects.equals(table.schema, rs.getString("TABLE_SCHEM"))
                    && Objects.equals(table.table, rs.getString("TABLE_NAME"))) {
                    int sequence = rs.getInt("KEY_SEQ");
                    String column = rs.getString("COLUMN_NAME");
                    if (sequence <= 0 || column == null || primaryKeys.putIfAbsent(sequence, column) != null) {
                        throw new SQLException("Invalid primary key sequence metadata");
                    }
                }
            }
        }
        return new java.util.LinkedHashSet<>(primaryKeys.values());
    }

    private List<ColumnMetadata> loadColumns(DatabaseMetaData metaData, TableRef table) throws SQLException {
        String escape = searchStringEscape(metaData);
        String schemaPattern = patternOrNull(table.schema, escape);
        String tablePattern = patternOrNull(table.table, escape);
        List<ColumnMetadata> columns = new ArrayList<>();
        try (ResultSet rs = metaData.getColumns(
            table.catalog,
            schemaPattern,
            tablePattern,
            "%")) {
            while (rs.next()) {
                if (!Objects.equals(table.catalog, rs.getString("TABLE_CAT"))
                    || !Objects.equals(table.schema, rs.getString("TABLE_SCHEM"))
                    || !Objects.equals(table.table, rs.getString("TABLE_NAME"))) {
                    continue;
                }
                columns.add(toColumn(rs));
            }
        }
        columns.sort((left, right) -> Integer.compare(left.ordinalPosition(), right.ordinalPosition()));
        return columns;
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

    private static String identifierQuote(DatabaseMetaData metaData) throws SQLException {
        String quote = metaData.getIdentifierQuoteString();
        if (quote == null || quote.isBlank() || " ".equals(quote)) {
            return "";
        }
        return quote;
    }

    private static String qualifiedTableSql(TableRef table, String quote, String dbType) {
        boolean mysqlLike = "mysql".equalsIgnoreCase(dbType) || "starrocks".equalsIgnoreCase(dbType);
        if (mysqlLike) {
            if (table.catalog != null) {
                return quote(table.catalog, quote) + "." + quote(table.table, quote);
            }
            if (table.schema != null) {
                return quote(table.schema, quote) + "." + quote(table.table, quote);
            }
            return quote(table.table, quote);
        }
        if (table.catalog != null && table.schema != null) {
            return quote(table.catalog, quote) + "." + quote(table.schema, quote) + "."
                + quote(table.table, quote);
        }
        if (table.catalog != null) {
            return quote(table.catalog, quote) + "." + quote(table.table, quote);
        }
        if (table.schema != null) {
            return quote(table.schema, quote) + "." + quote(table.table, quote);
        }
        return quote(table.table, quote);
    }

    private static String quote(String identifier, String quote) {
        if (identifier == null) {
            return "";
        }
        if (quote == null || quote.isEmpty()) {
            return identifier;
        }
        return quote + identifier.replace(quote, quote + quote) + quote;
    }

    private static void requireSimple(String identifier) {
        if (identifier != null && !identifier.matches(SIMPLE_IDENTIFIER)) {
            throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "IDENTIFIER_UNSUPPORTED",
                "目标数据库不支持安全引用该标识符");
        }
    }

    private static String patternOrNull(String literal, String escape) {
        if (literal == null) {
            return null;
        }
        if (escape == null || escape.length() != 1) {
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

    private static String searchStringEscape(DatabaseMetaData metaData) {
        try {
            return metaData.getSearchStringEscape();
        } catch (SQLException | AbstractMethodError ex) {
            return null;
        }
    }

    private static IdentifierMode identifierMode(DatabaseMetaData metaData) throws SQLException {
        if (metaData.storesUpperCaseIdentifiers()) {
            return IdentifierMode.UPPER;
        }
        if (metaData.storesLowerCaseIdentifiers()) {
            return IdentifierMode.LOWER;
        }
        return IdentifierMode.EXACT;
    }

    private static final class MetadataSnapshot {
        private final IdentifierMode mode;
        private final String defaultCatalog;
        private final String defaultSchema;
        private final List<TableRef> tables;

        private MetadataSnapshot(
            IdentifierMode mode,
            String defaultCatalog,
            String defaultSchema,
            List<TableRef> tables
        ) {
            this.mode = mode;
            this.defaultCatalog = defaultCatalog;
            this.defaultSchema = defaultSchema;
            this.tables = tables;
        }

        private static MetadataSnapshot load(Connection connection) throws SQLException {
            DatabaseMetaData metaData = connection.getMetaData();
            IdentifierMode mode = identifierMode(metaData);
            String defaultCatalog = safeCatalog(connection);
            String defaultSchema = safeSchema(connection);
            List<TableRef> tables = new ArrayList<>();
            Set<PhysicalTableKey> seen = new HashSet<>();
            try (ResultSet rs = metaData.getTables(null, null, "%", TABLE_TYPES)) {
                while (rs.next()) {
                    String catalog = rs.getString("TABLE_CAT");
                    String schema = rs.getString("TABLE_SCHEM");
                    String table = rs.getString("TABLE_NAME");
                    PhysicalTableKey key = new PhysicalTableKey(catalog, schema, table);
                    if (seen.add(key)) {
                        tables.add(new TableRef(catalog, schema, table, rs.getString("TABLE_TYPE")));
                    }
                }
            }
            return new MetadataSnapshot(mode, defaultCatalog, defaultSchema, List.copyOf(tables));
        }

        private TableRef resolve(TableIdentity identity, boolean ambiguousError) {
            if (identity == null || identity.table() == null) {
                return null;
            }
            String catalog = mode.normalize(identity.catalog() != null ? identity.catalog() : defaultCatalog);
            String schema = mode.normalize(identity.schema() != null ? identity.schema() : defaultSchema);
            String table = mode.normalize(identity.table());
            List<TableRef> matches = new ArrayList<>();
            for (TableRef candidate : tables) {
                if (Objects.equals(mode.normalize(candidate.catalog), catalog)
                    && Objects.equals(mode.normalize(candidate.schema), schema)
                    && Objects.equals(mode.normalize(candidate.table), table)) {
                    matches.add(candidate);
                }
            }
            if (matches.size() > 1) {
                if (ambiguousError) {
                    throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "目标表标识存在歧义");
                }
                return null;
            }
            return matches.isEmpty() ? null : matches.get(0);
        }

        private boolean authorized(List<TableIdentity> allowedTables, TableRef requested) {
            if (allowedTables == null) {
                return false;
            }
            for (TableIdentity allowed : allowedTables) {
                TableRef resolved = resolve(allowed, false);
                if (resolved != null && resolved.key().equals(requested.key())) {
                    return true;
                }
            }
            return false;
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
    }

    private record TableRef(String catalog, String schema, String table, String type) {
        private PhysicalTableKey key() {
            return new PhysicalTableKey(catalog, schema, table);
        }
    }
}
