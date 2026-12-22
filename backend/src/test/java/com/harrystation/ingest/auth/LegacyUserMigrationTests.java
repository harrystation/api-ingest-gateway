package com.harrystation.ingest.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class LegacyUserMigrationTests {

    @Test
    void v2MigrationPreservesLegacyPasswordAndAddsSafeDefaults() throws Exception {
        String url = "jdbc:h2:mem:legacy_user_" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        String oldHash = encoder.encode("OldPassword123!");

        Flyway.configure()
            .dataSource(url, "sa", "")
            .locations("classpath:db/migration")
            .target("1")
            .load()
            .migrate();
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             PreparedStatement insert = connection.prepareStatement(
                 "INSERT INTO sys_user (username, password_hash, enabled) VALUES ('legacy-user', ?, TRUE)")) {
            insert.setString(1, oldHash);
            insert.executeUpdate();
        }
        Flyway.configure()
            .dataSource(url, "sa", "")
            .locations("classpath:db/migration")
            .load()
            .migrate();

        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(
                 "SELECT password_hash, role, enabled, token_version, must_change_password "
                     + "FROM sys_user WHERE username = 'legacy-user'")) {
            assertTrue(resultSet.next());
            assertEquals(oldHash, resultSet.getString("password_hash"));
            assertTrue(encoder.matches("OldPassword123!", resultSet.getString("password_hash")));
            assertEquals("ADMIN", resultSet.getString("role"));
            assertTrue(resultSet.getBoolean("enabled"));
            assertEquals(0, resultSet.getInt("token_version"));
            assertEquals(false, resultSet.getBoolean("must_change_password"));
        }
    }
}
