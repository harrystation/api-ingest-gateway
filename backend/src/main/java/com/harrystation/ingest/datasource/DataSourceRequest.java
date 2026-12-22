package com.harrystation.ingest.datasource;

import jakarta.validation.constraints.Size;

/**
 * Data source create/update payload. On update, null non-password fields keep
 * the existing value; version is required for optimistic locking.
 */
public record DataSourceRequest(
    @Size(max = 128, message = "数据源名称不能超过 128 个字符") String name,
    Long driverId,
    @Size(max = 1000, message = "JDBC URL 不能超过 1000 个字符") String jdbcUrl,
    @Size(max = 128, message = "用户名不能超过 128 个字符") String username,
    @Size(max = 512, message = "密码不能超过 512 个字符") String password,
    PasswordAction passwordAction,
    Long version,
    WritePolicy writePolicy,
    Integer poolMax,
    Integer poolMin,
    Integer maxConcurrency,
    Integer connectionTimeoutMs,
    @Size(max = 64, message = "时区不能超过 64 个字符") String timezone,
    Boolean enabled
) {
}
