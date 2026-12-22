package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.common.CryptoService;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.token.ApiTokenRequest;
import com.harrystation.ingest.token.ApiTokenSecretResponse;
import com.harrystation.ingest.token.ApiTokenService;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/** Opt-in only: creates and drops one random schema on the isolated MySQL server. */
@EnabledIfEnvironmentVariable(named = "MYSQL_TARGET_TEST", matches = "true")
@SpringBootTest
@AutoConfigureMockMvc
class MySqlCrudIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private ApiTokenService tokenService;

    @Autowired
    private CryptoService cryptoService;

    @Test
    void verifiesSelectUpdateDeleteAndTransactionSemanticsOnMySql() throws Exception {
        String schema = "gateway_crud_review_" + UUID.randomUUID().toString().replace("-", "");
        String adminUrl = mySqlUrl(null);
        try (Connection admin = DriverManager.getConnection(
            adminUrl,
            System.getenv("MYSQL_USER"),
            System.getenv("MYSQL_PASSWORD"))) {
            try (Statement statement = admin.createStatement()) {
                statement.execute("CREATE DATABASE `" + schema + "`");
            }
            try {
                String targetUrl = mySqlUrl(schema);
                try (Connection target = DriverManager.getConnection(
                    targetUrl,
                    System.getenv("MYSQL_USER"),
                    System.getenv("MYSQL_PASSWORD"))) {
                    try (Statement statement = target.createStatement()) {
                        statement.execute("""
                            CREATE TABLE CRUD_ITEMS (
                                ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                                CODE VARCHAR(64) NOT NULL UNIQUE,
                                NAME VARCHAR(255),
                                AMOUNT DECIMAL(12, 2),
                                BIG_VALUE BIGINT,
                                CREATED_AT DATETIME
                            ) ENGINE=InnoDB
                            """);
                        statement.execute("""
                            CREATE TABLE MYISAM_ITEMS (
                                ID INT PRIMARY KEY,
                                CODE VARCHAR(32),
                                NAME VARCHAR(64)
                            ) ENGINE=MyISAM
                            """);
                        statement.execute("""
                            INSERT INTO CRUD_ITEMS (CODE, NAME, AMOUNT, BIG_VALUE, CREATED_AT)
                            VALUES
                                ('A', 'alpha', 123.45, 9007199254740993, '2026-12-22 10:20:30'),
                                ('B', 'beta', 2.00, 5, '2026-12-22 11:00:00'),
                                ('C', 'gamma', 3.00, 6, NULL),
                                ('D', 'delta', 4.00, 7, NULL)
                            """);
                        statement.execute("""
                            INSERT INTO MYISAM_ITEMS (ID, CODE, NAME)
                            VALUES (1, 'X', 'old-x'), (2, 'Y', 'old-y')
                            """);
                    }
                    long requiredSource = createDataSource(
                        targetUrl,
                        "mysql-crud-required-" + UUID.randomUUID(),
                        WritePolicy.REQUIRE_TRANSACTION);
                    String requiredToken = createToken(requiredSource, "CRUD_ITEMS");
                    long nonTransactionalSource = createDataSource(
                        targetUrl,
                        "mysql-crud-nontx-" + UUID.randomUUID(),
                        WritePolicy.ALLOW_NON_TRANSACTIONAL);
                    String nonTransactionalToken = createToken(nonTransactionalSource, "MYISAM_ITEMS");

                    dispatch(startAsync(requiredToken, """
                        {"operation":"SELECT","table":"CRUD_ITEMS",
                         "columns":["CODE","NAME","AMOUNT","BIG_VALUE","CREATED_AT"],
                         "where":[{"column":"CODE","op":"eq","value":"A"}]}
                        """))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.rows[0].CODE").value("A"))
                        .andExpect(jsonPath("$.data.rows[0].NAME").value("alpha"))
                        .andExpect(jsonPath("$.data.rows[0].AMOUNT").value("123.45"))
                        .andExpect(jsonPath("$.data.rows[0].BIG_VALUE").value("9007199254740993"))
                        .andExpect(jsonPath("$.data.rows[0].CREATED_AT").value("2026-12-22T10:20:30"));

                    dispatch(startAsync(requiredToken, """
                        {"operation":"UPDATE","table":"CRUD_ITEMS",
                         "values":{"NAME":"mysql-updated","AMOUNT":"222.22"},
                         "where":[{"column":"CODE","op":"eq","value":"A"}]}
                        """))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.affectedRows").value(1))
                        .andExpect(jsonPath("$.data.transactional").value(true));
                    assertEquals("mysql-updated", itemName(targetUrl, "A"));
                    assertEquals("222.22", itemAmount(targetUrl, "A"));

                    dispatch(startAsync(requiredToken, """
                        {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"ID":99},
                         "where":[{"column":"CODE","op":"eq","value":"A"}]}
                        """))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.message").value("主键列不可修改: ID"));

                    dispatch(startAsync(requiredToken, """
                        {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"CODE":"SAME"},
                         "where":[{"column":"CODE","op":"in","values":["C","D"]}]}
                        """))
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("TARGET_CONSTRAINT_VIOLATION"));
                    assertEquals("C", codeOf(targetUrl, "C"));
                    assertEquals("D", codeOf(targetUrl, "D"));

                    dispatch(startAsync(requiredToken, """
                        {"operation":"DELETE","table":"CRUD_ITEMS",
                         "where":[{"column":"CODE","op":"eq","value":"B"}]}
                        """))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.affectedRows").value(1));
                    assertEquals(3, count(targetUrl, "CRUD_ITEMS"));

                    dispatch(startAsync(nonTransactionalToken, """
                        {"operation":"UPDATE","table":"MYISAM_ITEMS","values":{"NAME":"bulk"},
                         "where":[{"column":"CODE","op":"in","values":["X","Y"]}]}
                        """))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.affectedRows").value(2))
                        .andExpect(jsonPath("$.data.transactional").value(false))
                        .andExpect(jsonPath("$.data.affectedRowsReliable").value(true));

                    dispatch(startAsync(nonTransactionalToken, """
                        {"operation":"DELETE","table":"MYISAM_ITEMS",
                         "where":[{"column":"CODE","op":"in","values":["X","Y"]}]}
                        """))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.affectedRows").value(2))
                        .andExpect(jsonPath("$.data.transactional").value(false));
                    assertEquals(0, count(targetUrl, "MYISAM_ITEMS"));
                }
            } finally {
                try (Statement statement = admin.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS `" + schema + "`");
                }
            }
        }
    }

    private ResultActions dispatch(MvcResult initial) throws Exception {
        return mockMvc.perform(asyncDispatch(initial));
    }

    private MvcResult startAsync(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    private long createDataSource(String url, String name, WritePolicy policy) {
        var mysql = driverRepository.findByCode("mysql").orElseThrow();
        return dataSourceRepository.insert(new DataSourceRecord(
            null,
            name,
            "mysql",
            mysql.id(),
            url,
            System.getenv("MYSQL_USER"),
            cryptoService.encrypt(System.getenv("MYSQL_PASSWORD")),
            policy,
            5,
            0,
            5,
            5000,
            "UTC",
            true,
            0,
            null,
            null));
    }

    private String createToken(long dataSourceId, String allowedTable) {
        ApiTokenSecretResponse created = tokenService.create(new ApiTokenRequest(
            "mysql-crud-" + UUID.randomUUID(),
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, allowedTable)),
            List.of(DataOperation.values()),
            true,
            null));
        return created.token();
    }

    private static String mySqlUrl(String schema) {
        return "jdbc:mysql://" + System.getenv("MYSQL_HOST") + ":" + System.getenv("MYSQL_PORT")
            + "/" + (schema == null ? "" : schema)
            + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    }

    private static String itemName(String url, String code) throws Exception {
        return singleString(url, "SELECT NAME FROM CRUD_ITEMS WHERE CODE = ?", code);
    }

    private static String itemAmount(String url, String code) throws Exception {
        try (Connection connection = DriverManager.getConnection(
            url, System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT AMOUNT FROM CRUD_ITEMS WHERE CODE = ?")) {
            statement.setString(1, code);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getBigDecimal(1).toPlainString();
            }
        }
    }

    private static String codeOf(String url, String code) throws Exception {
        return singleString(url, "SELECT CODE FROM CRUD_ITEMS WHERE CODE = ?", code);
    }

    private static String singleString(String url, String sql, String parameter) throws Exception {
        try (Connection connection = DriverManager.getConnection(
            url, System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, parameter);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getString(1);
            }
        }
    }

    private static int count(String url, String table) throws Exception {
        try (Connection connection = DriverManager.getConnection(
            url, System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            result.next();
            return result.getInt(1);
        }
    }
}
