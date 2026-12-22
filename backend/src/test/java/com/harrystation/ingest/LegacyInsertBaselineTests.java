package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.apikey.ApiKeyRecord;
import com.harrystation.ingest.apikey.ApiKeyRepository;
import com.harrystation.ingest.common.TokenUtil;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRecord;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Step 1 baseline: the legacy /api/insert contract must keep working while V1.1 is built.
 */
@SpringBootTest
@AutoConfigureMockMvc
class LegacyInsertBaselineTests {

    private static final String TARGET_URL =
        "jdbc:h2:mem:legacy_baseline_target;MODE=MySQL;DB_CLOSE_DELAY=-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    private String rawKey;

    @BeforeEach
    void setUp() throws Exception {
        try (Connection connection = DriverManager.getConnection(TARGET_URL, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE IF NOT EXISTS LEGACY_BASELINE (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    NAME VARCHAR(100),
                    AMOUNT DECIMAL(10, 2)
                )
                """);
            statement.execute("DELETE FROM LEGACY_BASELINE");
        }

        JdbcDriverRecord h2Driver = driverRepository.findByCode("h2")
            .orElseThrow(() -> new IllegalStateException("H2 builtin driver is missing"));
        String dataSourceName = "legacy-baseline-" + UUID.randomUUID();
        long dataSourceId = dataSourceRepository.insert(new DataSourceRecord(
            null,
            dataSourceName,
            "h2",
            h2Driver.id(),
            TARGET_URL,
            "sa",
            "",
            WritePolicy.REQUIRE_TRANSACTION,
            5,
            0,
            5,
            3000,
            null,
            true,
            0,
            null,
            null));

        rawKey = "ak_" + UUID.randomUUID().toString().replace("-", "");
        apiKeyRepository.insert(new ApiKeyRecord(
            null,
            "legacy-baseline-key",
            dataSourceId,
            TokenUtil.sha256Hex(rawKey),
            rawKey.substring(0, 12),
            "LEGACY_BASELINE",
            true,
            null,
            null));
    }

    @Test
    void legacyConstraintFailureRemains400AndRollsBack() throws Exception {
        var initial = mockMvc.perform(post("/api/insert").header("X-API-Key", rawKey)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"table\":\"LEGACY_BASELINE\",\"insert_data\":[{\"id\":99999,\"name\":\"a\"},{\"id\":99999,\"name\":\"b\"}]}"))
            .andExpect(request().asyncStarted()).andReturn();
        mockMvc.perform(asyncDispatch(initial)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(400));
        try (var connection = DriverManager.getConnection(TARGET_URL, "sa", "");
             var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT COUNT(*) FROM LEGACY_BASELINE")) {
            result.next(); assertEquals(0, result.getInt(1));
        }
    }

    @Test
    void legacyInsertObjectArrayStillWorks() throws Exception {
        String body = """
            {
              "requestId": "legacy-baseline-1",
              "table": "LEGACY_BASELINE",
              "insert_data": [
                {"name": "one", "amount": "12.34"},
                {"name": "two", "amount": "56.78"}
              ]
            }
            """;

        var asyncResult = mockMvc.perform(post("/api/insert")
                .header("X-API-Key", rawKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();

        mockMvc.perform(asyncDispatch(asyncResult))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0))
            .andExpect(jsonPath("$.message").value("ok"))
            .andExpect(jsonPath("$.requestId").value("legacy-baseline-1"))
            .andExpect(jsonPath("$.table").value("LEGACY_BASELINE"))
            .andExpect(jsonPath("$.rows").value(2))
            .andExpect(jsonPath("$.affected").value(2));

        try (Connection connection = DriverManager.getConnection(TARGET_URL, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(
                 "SELECT COUNT(*), SUM(AMOUNT) FROM LEGACY_BASELINE")) {
            resultSet.next();
            assertEquals(2, resultSet.getInt(1));
            assertEquals(0, new BigDecimal("69.12").compareTo(resultSet.getBigDecimal(2)));
        }
    }

    @Test
    void legacyMixedFieldSetsStillUseLegacyGrouping() throws Exception {
        String body = """
            {
              "requestId": "legacy-baseline-mixed",
              "table": "LEGACY_BASELINE",
              "insert_data": [
                {"name": "one"},
                {"name": "two", "amount": "3.00"}
              ]
            }
            """;

        var asyncResult = mockMvc.perform(post("/api/insert")
                .header("X-API-Key", rawKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();

        mockMvc.perform(asyncDispatch(asyncResult))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.rows").value(2))
            .andExpect(jsonPath("$.affected").value(2));

        try (Connection connection = DriverManager.getConnection(TARGET_URL, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(
                 "SELECT COUNT(*), SUM(AMOUNT) FROM LEGACY_BASELINE")) {
            resultSet.next();
            assertEquals(2, resultSet.getInt(1));
            assertEquals(0, new BigDecimal("3.00").compareTo(resultSet.getBigDecimal(2)));
        }
    }

    @Test
    void legacyInsertErrorKeepsNumericCodeContract() throws Exception {
        String body = """
            {
              "requestId": "legacy-baseline-2",
              "table": "LEGACY_BASELINE",
              "insert_data": [{"name": "no-key"}]
            }
            """;

        mockMvc.perform(post("/api/insert")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value(401))
            .andExpect(jsonPath("$.message").value("缺少 API Key"))
            .andExpect(jsonPath("$.traceId").doesNotExist());
    }

    @Test
    void legacyUnsupportedMediaTypeKeeps415AndNumericCode() throws Exception {
        String body = """
            {
              "requestId": "legacy-baseline-3",
              "table": "LEGACY_BASELINE",
              "insert_data": [{"name": "wrong-media-type"}]
            }
            """;

        mockMvc.perform(post("/api/insert")
                .contentType(MediaType.TEXT_PLAIN)
                .content(body))
            .andExpect(status().isUnsupportedMediaType())
            .andExpect(jsonPath("$.code").value(415))
            .andExpect(jsonPath("$.message").exists());
    }
}
