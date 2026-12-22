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
 * Applies the data source write policy to one insert request. The policy is a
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

    private <T> WriteOutcome<T> executeNonTransactional(
        Connection connection,
        int rowCount,
        WriteWork<T> work
    ) {
        if (rowCount > 1) {
            throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "ATOMIC_BATCH_UNSUPPORTED",
                "非事务模式每请求只允许单行 INSERT");
        }
        try {
            if (!connection.getAutoCommit()) {
                connection.setAutoCommit(true);
            }
            T value = work.run(connection);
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
        try {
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
                rollbackQuietly(connection, ex);
                throw ex;
            } catch (SQLException ex) {
                rollbackQuietly(connection, ex);
                throw JdbcErrors.targetError(ex);
            } catch (RuntimeException ex) {
                rollbackQuietly(connection, ex);
                throw ex;
            } catch (Exception ex) {
                rollbackQuietly(connection, ex);
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "写入失败");
            }
            try {
                connection.commit();
            } catch (SQLException ex) {
                throw JdbcErrors.resultUncertain(ex);
            }
            return new WriteOutcome<>(value, true);
        } catch (ApiException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw transactionUnsupported();
        } finally {
            if (transactionStarted) {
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

    private static void rollbackQuietly(Connection connection, Throwable failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackEx) {
            failure.addSuppressed(rollbackEx);
        }
    }

    @FunctionalInterface
    public interface WriteWork<T> {
        T run(Connection connection) throws Exception;
    }

    public record WriteOutcome<T>(T value, boolean transactional) {
    }
}
