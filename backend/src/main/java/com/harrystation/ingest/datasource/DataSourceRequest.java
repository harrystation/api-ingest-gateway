package com.harrystation.ingest.datasource;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = true)
public record DataSourceRequest(
    @NotBlank(message = "数据源名称不能为空")
    @Size(max = 128, message = "数据源名称不能超过 128 个字符")
    String name,

    @NotBlank(message = "数据库类型不能为空")
    String dbType,

    @Size(max = 255, message = "host 不能超过 255 个字符")
    String host,

    @Min(value = 1, message = "端口范围是 1-65535")
    @Max(value = 65535, message = "端口范围是 1-65535")
    Integer port,

    @Size(max = 128, message = "数据库名不能超过 128 个字符")
    String dbName,

    @Size(max = 1000, message = "JDBC URL 不能超过 1000 个字符")
    String jdbcUrl,

    @Size(max = 128, message = "用户名不能超过 128 个字符")
    String username,

    @Size(max = 512, message = "密码不能超过 512 个字符")
    String password,

    Boolean enabled
) {
}
