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

    public static ApiException dataConnectionFailed(Throwable throwable) {
        SQLException sql = findSql(throwable);
        String message = sql == null || sql.getMessage() == null ? "" : sql.getMessage();
        if (sql instanceof java.sql.SQLTransientConnectionException
            && message.toLowerCase(java.util.Locale.ROOT).contains("connection is not available")) {
            return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "CONNECTION_POOL_TIMEOUT",
                "目标连接池获取连接超时",
                sql.getSQLState(),
                sql.getErrorCode());
        }
        return new ApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "DATASOURCE_UNAVAILABLE",
            "目标数据源不可用",
            sql == null ? null : sql.getSQLState(),
            sql == null ? null : sql.getErrorCode());
    }

    public static ApiException resultUncertain(Throwable throwable) {
        SQLException sql = findSql(throwable);
        return new ApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "TARGET_RESULT_UNCERTAIN",
            "目标数据库提交结果不确定",
            sql == null ? null : sql.getSQLState(),
            sql == null ? null : sql.getErrorCode());
    }

    public static ApiException targetError(Throwable throwable) {
        SQLException sql = findSql(throwable);
        String state = sql == null ? null : sql.getSQLState();
        Integer vendor = sql == null ? null : sql.getErrorCode();
        int vendorCode = vendor == null ? 0 : vendor;
        if (vendorCode == 50200 || vendorCode == 1205 || "41000".equals(state)) {
            return new ApiException(
                HttpStatus.GATEWAY_TIMEOUT,
                "TARGET_LOCK_TIMEOUT",
                "目标数据库锁等待超时",
                state,
                vendor);
        }
        if (sql instanceof java.sql.SQLTimeoutException
            || "HYT00".equals(state)
            || "57014".equals(state)) {
            return new ApiException(
                HttpStatus.GATEWAY_TIMEOUT,
                "TARGET_TIMEOUT",
                "目标数据库执行超时",
                state,
                vendor);
        }
        if ("40001".equals(state) || "40P01".equals(state)) {
            return new ApiException(
                HttpStatus.CONFLICT,
                "TARGET_DEADLOCK",
                "目标数据库发生死锁或事务冲突",
                state,
                vendor);
        }
        if (sql instanceof java.sql.SQLIntegrityConstraintViolationException
            || (state != null && state.startsWith("23"))) {
            return new ApiException(
                HttpStatus.CONFLICT,
                "TARGET_CONSTRAINT_VIOLATION",
                "目标数据库约束冲突",
                state,
                vendor);
        }
        return new ApiException(
            HttpStatus.BAD_GATEWAY,
            "TARGET_SQL_ERROR",
            "目标数据库执行失败",
            state,
            vendor);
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
