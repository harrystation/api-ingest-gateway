package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.WritePolicy;
import java.sql.Connection;
import java.sql.SQLException;
import org.springframework.http.HttpStatus;

public final class TableTransactionSupport {
    private TableTransactionSupport() { }
    public static void require(Connection connection, DataSourceRecord source, ResolvedTable table) {
        if (source.writePolicy() == WritePolicy.ALLOW_NON_TRANSACTIONAL) return;
        DataExecutionControl.ensureActiveIfCurrent();
        try {
            var metadata = connection.getMetaData();
            String product = metadata.getDatabaseProductName();
            if (!metadata.supportsTransactions()) throw unsupported();
            if ("H2".equalsIgnoreCase(product) && !"VIEW".equalsIgnoreCase(table.type())) return;
            if ("MySQL".equalsIgnoreCase(product)) {
                try (var statement = connection.prepareStatement(
                    "SELECT t.ENGINE FROM information_schema.TABLES t "
                    + "WHERE t.TABLE_SCHEMA = ? AND t.TABLE_NAME = ? AND t.TABLE_TYPE = 'BASE TABLE'")) {
                    DataExecutionControl.registerStatementIfCurrent(statement);
                    int timeoutSeconds = DataExecutionControl.effectiveStatementTimeoutSeconds(5);
                    if (timeoutSeconds > 0) {
                        statement.setQueryTimeout(timeoutSeconds);
                    }
                    statement.setString(1, table.catalog() != null ? table.catalog() : table.schema());
                    statement.setString(2, table.table());
                    try (var result = statement.executeQuery()) {
                        // Conservative: reject views, unknown engines and nontransactional tables.
                        if (result.next() && "InnoDB".equalsIgnoreCase(result.getString(1)) && !result.next()) return;
                    }
                }
            }
            throw unsupported();
        } catch (SQLException ex) {
            throw unsupported();
        }
    }
    private static ApiException unsupported() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "TRANSACTION_UNSUPPORTED",
            "无法确认目标表的事务保证；请使用已验证事务表或显式选择非事务策略");
    }
}
