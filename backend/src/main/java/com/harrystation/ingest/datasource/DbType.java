package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.ApiException;
import org.springframework.http.HttpStatus;

public enum DbType {

    MYSQL("mysql", "com.mysql.cj.jdbc.Driver", 3306),
    STARROCKS("starrocks", "com.mysql.cj.jdbc.Driver", 9030),
    H2("h2", "org.h2.Driver", null);

    private final String code;
    private final String driverClassName;
    private final Integer defaultPort;

    DbType(String code, String driverClassName, Integer defaultPort) {
        this.code = code;
        this.driverClassName = driverClassName;
        this.defaultPort = defaultPort;
    }

    public static DbType from(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "数据库类型不能为空");
        }
        String normalized = raw.trim().toLowerCase();
        for (DbType type : values()) {
            if (type.code.equals(normalized)) {
                return type;
            }
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "不支持的数据库类型: " + raw);
    }

    public String resolveJdbcUrl(String host, Integer port, String dbName, String jdbcUrl) {
        if (jdbcUrl != null && !jdbcUrl.isBlank()) {
            return jdbcUrl.trim();
        }
        if (this == H2) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "H2 数据源必须填写 JDBC URL");
        }
        if (host == null || host.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "host 不能为空");
        }
        if (dbName == null || dbName.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "数据库名不能为空");
        }
        int resolvedPort = port == null ? defaultPort : port;
        return "jdbc:mysql://" + host.trim() + ":" + resolvedPort + "/" + dbName.trim()
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=10000";
    }

    public String code() {
        return code;
    }

    public String driverClassName() {
        return driverClassName;
    }
}
