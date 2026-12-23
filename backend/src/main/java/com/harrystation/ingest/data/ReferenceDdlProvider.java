package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Produces reference-only DDL for one already-authorized, resolved table.
 * Native DDL is read only for MySQL-compatible dialects; other drivers use
 * bounded JDBC metadata generation. Timeout/cancellation/connection failures
 * are never converted into a successful fallback.
 */
@Component
public class ReferenceDdlProvider {

    public record DdlResult(String ddl, String source, boolean exact) {
    }

    private final SystemConfigService configService;
    private final ResponseSizeGuard responseSizeGuard;

    public ReferenceDdlProvider(
        SystemConfigService configService,
        ResponseSizeGuard responseSizeGuard
    ) {
        this.configService = configService;
        this.responseSizeGuard = responseSizeGuard;
    }

    public DdlResult describe(
        Connection connection,
        DataSourceRecord dataSource,
        ResolvedTable table
    ) {
        if (supportsNative(dataSource.dbType())) {
            DdlResult nativeResult = nativeDdl(connection, table);
            if (nativeResult != null) {
                return nativeResult;
            }
        }
        String generated = metadataDdl(table, dataSource.dbType());
        if (generated == null) {
            return new DdlResult(null, "NONE", false);
        }
        return new DdlResult(generated, "JDBC_METADATA", false);
    }

    private DdlResult nativeDdl(Connection connection, ResolvedTable table) {
        DataExecutionControl.ensureActiveIfCurrent();
        String sql = "SHOW CREATE TABLE " + table.qualifiedTableSql();
        try (Statement statement = connection.createStatement()) {
            DataExecutionControl.registerStatementIfCurrent(statement);
            int timeoutSeconds = DataExecutionControl.effectiveStatementTimeoutSeconds(
                configService.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10));
            if (timeoutSeconds > 0) {
                statement.setQueryTimeout(timeoutSeconds);
            }
            try (ResultSet result = statement.executeQuery(sql)) {
                if (!result.next() || result.getMetaData().getColumnCount() < 2) {
                    return null;
                }
                ResponseBudget budget = new ResponseBudget(responseSizeGuard.maxSelectResponseBytes());
                String ddl = BoundedJsonTextReader.read(result, 2, budget);
                if (ddl == null || ddl.isBlank()) {
                    return null;
                }
                DataExecutionControl.ensureActiveIfCurrent();
                return new DdlResult(ddl, "DATABASE", true);
            }
        } catch (SQLFeatureNotSupportedException ex) {
            return null;
        } catch (SQLException ex) {
            throw JdbcErrors.targetError(ex);
        }
    }

    private String metadataDdl(ResolvedTable table, String dbType) {
        String type = table.type() == null ? "" : table.type().toUpperCase(Locale.ROOT);
        if (type.contains("VIEW")) {
            return null;
        }
        DdlTextBuilder ddl = new DdlTextBuilder(responseSizeGuard.maxSelectResponseBytes());
        ddl.append("CREATE TABLE ").append(table.qualifiedTableSql()).append(" (");
        for (int i = 0; i < table.columns().size(); i++) {
            if (i > 0) {
                ddl.append(",");
            }
            ddl.append("\n  ");
            appendColumn(ddl, table, table.columns().get(i), dbType);
        }
        List<String> primaryKeyColumns = new ArrayList<>();
        for (ColumnMetadata column : table.columns()) {
            if (table.primaryKeys().contains(column.columnName())) {
                primaryKeyColumns.add(table.sqlColumn(column.columnName()));
            }
        }
        if (!primaryKeyColumns.isEmpty()) {
            ddl.append(",\n  PRIMARY KEY (").append(String.join(", ", primaryKeyColumns)).append(")");
        }
        ddl.append("\n)");
        return ddl.toString();
    }

    private static void appendColumn(
        DdlTextBuilder ddl,
        ResolvedTable table,
        ColumnMetadata column,
        String dbType
    ) {
        ddl.append(table.sqlColumn(column.columnName())).append(" ");
        String typeName = column.typeName() == null || column.typeName().isBlank()
            ? "UNKNOWN"
            : column.typeName();
        ddl.append(typeName);
        if (column.columnSize() > 0 && hasSize(column.sqlType())) {
            ddl.append("(").append(Integer.toString(column.columnSize()));
            if (column.sqlType() == Types.DECIMAL || column.sqlType() == Types.NUMERIC) {
                ddl.append(",").append(Integer.toString(
                    column.decimalDigits() == null ? 0 : column.decimalDigits()));
            }
            ddl.append(")");
        }
        if (!column.nullable()) {
            ddl.append(" NOT NULL");
        }
        if (column.defaultValue() != null) {
            ddl.append(" DEFAULT ").append(column.defaultValue());
        }
        if (column.autoIncrement()) {
            if ("mysql".equalsIgnoreCase(dbType) || "starrocks".equalsIgnoreCase(dbType)) {
                ddl.append(" AUTO_INCREMENT");
            } else {
                ddl.append(" GENERATED BY DEFAULT AS IDENTITY");
            }
        }
        if (column.generated()) {
            ddl.append(" GENERATED");
        }
    }

    private static boolean hasSize(int sqlType) {
        return switch (sqlType) {
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
                Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR,
                Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY,
                Types.DECIMAL, Types.NUMERIC -> true;
            default -> false;
        };
    }

    private static boolean supportsNative(String dbType) {
        return "mysql".equalsIgnoreCase(dbType) || "starrocks".equalsIgnoreCase(dbType);
    }

    private static final class DdlTextBuilder {
        private final StringBuilder value = new StringBuilder(256);
        private final long maxChars;

        private DdlTextBuilder(long maxChars) {
            this.maxChars = Math.max(0L, maxChars);
        }

        private DdlTextBuilder append(String text) {
            if (text == null) {
                return this;
            }
            if (text.length() > maxChars - value.length()) {
                throw ResponseBudget.responseTooLarge();
            }
            value.append(text);
            return this;
        }

        @Override
        public String toString() {
            return value.toString();
        }
    }
}
