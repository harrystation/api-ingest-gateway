package com.harrystation.ingest.data;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class MutationSqlExecutor {

    private final SystemConfigService configService;

    public MutationSqlExecutor(SystemConfigService configService) {
        this.configService = configService;
    }

    public MutationWriteResult update(
        Connection connection,
        ResolvedTable table,
        UpdatePlan plan
    ) throws SQLException {
        if (plan.valueColumns().isEmpty() || plan.where().sql().isEmpty()) {
            throw new IllegalArgumentException("UPDATE requires values and where");
        }
        DataExecutionControl.ensureActiveIfCurrent();
        String setSql = plan.valueColumns().stream()
            .map(column -> table.sqlColumn(column.columnName()) + " = ?")
            .collect(Collectors.joining(", "));
        String sql = "UPDATE " + table.qualifiedTableSql() + " SET " + setSql + " " + plan.where().sql();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            DataExecutionControl.registerStatementIfCurrent(statement);
            applyTimeout(statement);
            JdbcValueBinder.bindAll(statement, 1, plan.valueColumns(), plan.values());
            int offset = 1 + plan.valueColumns().size();
            JdbcValueBinder.bindAll(
                statement,
                offset,
                plan.where().parameterColumns(),
                plan.where().parameters());
            return count(statement.executeUpdate());
        }
    }

    public MutationWriteResult delete(
        Connection connection,
        ResolvedTable table,
        DeletePlan plan
    ) throws SQLException {
        if (plan.where().sql().isEmpty()) {
            throw new IllegalArgumentException("DELETE requires where");
        }
        DataExecutionControl.ensureActiveIfCurrent();
        String sql = "DELETE FROM " + table.qualifiedTableSql() + " " + plan.where().sql();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            DataExecutionControl.registerStatementIfCurrent(statement);
            applyTimeout(statement);
            JdbcValueBinder.bindAll(
                statement,
                1,
                plan.where().parameterColumns(),
                plan.where().parameters());
            return count(statement.executeUpdate());
        }
    }

    private void applyTimeout(PreparedStatement statement) throws SQLException {
        int timeoutSeconds = DataExecutionControl.effectiveStatementTimeoutSeconds(
            configService.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10));
        if (timeoutSeconds > 0) {
            statement.setQueryTimeout(timeoutSeconds);
        }
    }

    private static MutationWriteResult count(int affected) throws SQLException {
        if (affected == Statement.SUCCESS_NO_INFO) {
            return new MutationWriteResult(null, false);
        }
        if (affected < 0) {
            throw new SQLException("JDBC mutation execution failed");
        }
        return new MutationWriteResult((long) affected, true);
    }
}
