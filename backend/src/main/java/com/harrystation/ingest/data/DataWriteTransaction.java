package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.WritePolicy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Applies the data source write policy to one write request. The policy is a
 * declared atomicity contract, not a claim that the gateway can prove every
 * table engine supports transactions. A REQUIRED data source whose JDBC driver
 * cannot provide transactions is rejected before writing.
 */
@Service
public class DataWriteTransaction {

    public <T> WriteOutcome<T> execute(
        Connection connection,
        DataSourceRecord dataSource,
        int rowCount,
        WriteWork<T> work
    ) {
        WritePolicy policy = dataSource.writePolicy() == null
            ? WritePolicy.REQUIRE_TRANSACTION
            : dataSource.writePolicy();
        if (policy == WritePolicy.ALLOW_NON_TRANSACTIONAL) {
            return executeNonTransactional(connection, rowCount, work);
        }
        return executeTransactional(connection, work);
    }

    /**
     * One conditional UPDATE/DELETE statement is a single DML for the
     * non-transactional policy even when the database reports many affected
     * rows. rowCount here is statement count, not INSERT batch size.
     */
    public <T> WriteOutcome<T> executeSingleDml(
        Connection connection,
        DataSourceRecord dataSource,
        WriteWork<T> work
    ) {
        return execute(connection, dataSource, 1, work);
    }

    private <T> WriteOutcome<T> executeNonTransactional(
        Connection connection,
        int rowCount,
        WriteWork<T> work
    ) {
        if (rowCount > 1) {
            throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "ATOMIC_BATCH_UNSUPPORTED",
                "非事务模式每请求只允许一条 DML，多行 INSERT 不支持");
        }
        try {
            DataExecutionControl.ensureActiveIfCurrent();
            if (!connection.getAutoCommit()) {
                connection.setAutoCommit(true);
            }
            T value = work.run(connection);
            DataExecutionControl.ensureActiveIfCurrent();
            return new WriteOutcome<>(value, false);
        } catch (ApiException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw JdbcErrors.targetError(ex);
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "写入失败");
        }
    }

    private <T> WriteOutcome<T> executeTransactional(Connection connection, WriteWork<T> work) {
        boolean transactionStarted = false;
        boolean resolved = false;
        try {
            DataExecutionControl.ensureActiveIfCurrent();
            DatabaseMetaData metaData = connection.getMetaData();
            if (!metaData.supportsTransactions()) {
                throw transactionUnsupported();
            }
            if (connection.getAutoCommit()) {
                connection.setAutoCommit(false);
            }
            transactionStarted = true;
            T value;
            try {
                value = work.run(connection);
            } catch (ApiException ex) {
                resolved = rollback(connection, ex);
                throw ex;
            } catch (SQLException ex) {
                resolved = rollback(connection, ex);
                throw JdbcErrors.targetError(ex);
            } catch (RuntimeException ex) {
                resolved = rollback(connection, ex);
                throw ex;
            } catch (Exception ex) {
                resolved = rollback(connection, ex);
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "写入失败");
            }
            DataExecutionControl.ensureActiveIfCurrent();
            try {
                connection.commit();
                resolved = true;
            } catch (SQLException ex) {
                throw JdbcErrors.resultUncertain(ex);
            }
            DataExecutionControl.ensureActiveIfCurrent();
            return new WriteOutcome<>(value, true);
        } catch (ApiException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw transactionUnsupported();
        } finally {
            if (transactionStarted && !resolved) {
                try { connection.abort(Runnable::run); } catch (Exception ignored) { }
            } else if (transactionStarted) {
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException ignored) {
                    // HikariCP resets connection state when the connection is returned.
                }
            }
        }
    }

    private static ApiException transactionUnsupported() {
        return new ApiException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "TRANSACTION_UNSUPPORTED",
            "目标数据库无法提供事务保证");
    }

    private static boolean rollback(Connection connection, Throwable failure) {
        try {
            connection.rollback();
            return true;
        } catch (SQLException rollbackEx) {
            failure.addSuppressed(rollbackEx);
            throw JdbcErrors.resultUncertain(rollbackEx);
        }
    }

    @FunctionalInterface
    public interface WriteWork<T> {
        T run(Connection connection) throws Exception;
    }

    public record WriteOutcome<T>(T value, boolean transactional) {
    }
}
