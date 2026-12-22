package com.harrystation.ingest.common;

import java.sql.SQLException;
import org.springframework.http.HttpStatus;

public final class JdbcErrors {

    private JdbcErrors() {
    }

    public static ApiException connectionFailed(Throwable throwable) {
        SQLException sql = findSql(throwable);
        return new ApiException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "CONNECTION_FAILED",
            "连接失败，请检查驱动、JDBC URL、账号密码和网络",
            sql == null ? null : sql.getSQLState(),
            sql == null ? null : sql.getErrorCode(),
            null,
            null);
    }

    public static ApiException metadataFailed(Throwable throwable) {
        SQLException sql = findSql(throwable);
        return new ApiException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "METADATA_READ_FAILED",
            "读取数据库元数据失败",
            sql == null ? null : sql.getSQLState(),
            sql == null ? null : sql.getErrorCode(),
            null,
            null);
    }

    public static SQLException findSql(Throwable throwable) {
        Throwable current = throwable;
        SQLException found = null;
        int guard = 0;
        while (current != null && guard++ < 32) {
            if (current instanceof SQLException sqlException) {
                found = sqlException;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return found;
    }
}
