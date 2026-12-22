package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.ApiException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/**
 * The gateway has dedicated username/password fields. Recognized credentials
 * embedded in a JDBC URL are rejected on write and masked on any read of legacy
 * rows so a password-bearing URL is never returned by the management API.
 */
public final class JdbcUrlPolicy {

    private static final Pattern USERINFO = Pattern.compile("(?i)^(jdbc:[a-z0-9+.-]+://)([^/?#;]*)@");
    private static final Pattern ORACLE_THIN_CREDENTIALS =
        Pattern.compile("(?i)^(jdbc:oracle:thin:)([^@]+)@");
    private static final Pattern PASSWORD_PARAMETER = Pattern.compile(
        "(?i)((?:^|[?&;])(?:[a-z0-9_.-]*password|passwd|pwd)=)([^&;]*)");

    private JdbcUrlPolicy() {
    }

    public static void rejectEmbeddedCredentials(String jdbcUrl) {
        if (hasEmbeddedCredentials(jdbcUrl)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "JDBC URL 不能内嵌用户名或密码，请使用 username/password 字段");
        }
    }

    public static boolean hasEmbeddedCredentials(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return false;
        }
        if (USERINFO.matcher(jdbcUrl).find()) {
            return true;
        }
        Matcher oracle = ORACLE_THIN_CREDENTIALS.matcher(jdbcUrl);
        if (oracle.find() && !oracle.group(2).isBlank()) {
            return true;
        }
        return PASSWORD_PARAMETER.matcher(jdbcUrl).find();
    }

    public static String sanitizeForDisplay(String jdbcUrl) {
        if (jdbcUrl == null) {
            return null;
        }
        String sanitized = USERINFO.matcher(jdbcUrl).replaceFirst("$1***@");
        Matcher oracle = ORACLE_THIN_CREDENTIALS.matcher(sanitized);
        if (oracle.find() && !oracle.group(2).isBlank()) {
            sanitized = oracle.replaceFirst("$1***@");
        }
        return PASSWORD_PARAMETER.matcher(sanitized).replaceAll("$1***");
    }
}
