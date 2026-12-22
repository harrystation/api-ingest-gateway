package com.harrystation.ingest.tools;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

public class MySqlSchemaAdmin {
    public static void main(String[] args) throws Exception {
        String action = args[0];
        String schema = args[1];
        String host = requireEnv("MYSQL_HOST");
        String port = requireEnv("MYSQL_PORT");
        String user = requireEnv("MYSQL_USER");
        String password = requireEnv("MYSQL_PASSWORD");
        String url = "jdbc:mysql://" + host + ":" + port
            + "/?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement()) {
            if ("create".equals(action)) {
                statement.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            } else if ("drop".equals(action)) {
                statement.execute("DROP DATABASE IF EXISTS `" + schema + "`");
            } else {
                throw new IllegalArgumentException("unknown action");
            }
            System.out.println(action + "_ok=" + schema);
        }
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("missing env " + name);
        }
        return value;
    }
}
