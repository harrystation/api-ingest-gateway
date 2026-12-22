package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.common.TokenUtil;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.driver.JdbcDriverRegistry;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DriverAndDataSourceApiTests {

    private static final String TARGET_URL =
        "jdbc:h2:mem:step2_target;MODE=MySQL;DB_CLOSE_DELAY=-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSourceRegistry dataSourceRegistry;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private JdbcDriverRegistry driverRegistry;

    private String adminToken;

    @BeforeEach
    void prepare() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"admin\"}"))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode loginJson = objectMapper.readTree(login.getResponse().getContentAsString());
        adminToken = loginJson.get("accessToken").asText();

        try (Connection connection = DriverManager.getConnection(TARGET_URL, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE IF NOT EXISTS STEP2_TEST (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    NAME VARCHAR(100),
                    SCORE DECIMAL(10, 2)
                )
                """);
            statement.execute("DELETE FROM STEP2_TEST");
        }
    }

    @Test
    void uploadedDriverCanRunMetadataAndReferenceChecks() throws Exception {
        String code = "h2u" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        Path h2Jar = Path.of(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue(Files.isRegularFile(h2Jar));

        MockMultipartFile jar = new MockMultipartFile(
            "file",
            "../../evil-h2.jar",
            "application/java-archive",
            Files.readAllBytes(h2Jar));
        MvcResult upload = mockMvc.perform(multipart("/api/admin/jdbc-drivers/upload")
                .file(jar)
                .param("code", code)
                .param("name", "Step2 H2")
                .param("driverClass", "org.h2.Driver")
                .param("versionLabel", "h2-test")
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(code))
            .andExpect(jsonPath("$.builtin").value(false))
            .andExpect(jsonPath("$.jarFileName").value("evil-h2.jar"))
            .andReturn();
        long driverId = Long.parseLong(objectMapper.readTree(upload.getResponse().getContentAsString())
            .get("id").asText());
        createH2TableUsingLoadedDriver(driverId);

        String storedPath = jdbcTemplate.queryForObject(
            "SELECT f.stored_path FROM plugin_file f JOIN jdbc_driver d ON d.jar_file_id = f.id WHERE d.id = ?",
            String.class,
            driverId);
        assertNotNull(storedPath);
        Path storageRoot = Path.of("target/test-storage").toAbsolutePath().normalize();
        Path stored = Path.of(storedPath).toAbsolutePath().normalize();
        assertTrue(stored.startsWith(storageRoot.resolve("plugins/jdbc")));
        assertFalse(stored.getFileName().toString().contains("evil"));

        String name = "step2-uploaded-" + UUID.randomUUID();
        MvcResult created = mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createDataSourceJson(name, driverId, TARGET_URL, "sa", "")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.driverId").value(Long.toString(driverId)))
            .andExpect(jsonPath("$.driverCode").value(code))
            .andExpect(jsonPath("$.hasPassword").value(false))
            .andExpect(jsonPath("$.version").value(0))
            .andReturn();
        long dataSourceId = Long.parseLong(objectMapper.readTree(created.getResponse().getContentAsString())
            .get("id").asText());

        mockMvc.perform(post("/api/admin/datasources/{id}/test", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.productName").value("H2"));

        MvcResult tables = mockMvc.perform(get("/api/admin/datasources/{id}/tables", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode tableNode = objectMapper.readTree(tables.getResponse().getContentAsString()).get("tables");
        boolean foundTable = false;
        for (JsonNode table : tableNode) {
            if ("STEP2_TEST".equalsIgnoreCase(table.get("table").asText())) {
                foundTable = true;
            }
        }
        assertTrue(foundTable);

        MvcResult columns = mockMvc.perform(get("/api/admin/datasources/{id}/columns", dataSourceId)
                .param("table", "STEP2_TEST")
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode columnNodes = objectMapper.readTree(columns.getResponse().getContentAsString()).get("columns");
        boolean foundName = false;
        for (JsonNode column : columnNodes) {
            if ("NAME".equalsIgnoreCase(column.get("columnName").asText())) {
                foundName = true;
            }
        }
        assertTrue(foundName);
        assertTrue(dataSourceRegistry.hasPool(dataSourceId));

        mockMvc.perform(delete("/api/admin/jdbc-drivers/{id}", driverId)
                .header("Authorization", auth()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("DRIVER_IN_USE"));

        mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk());
        assertFalse(dataSourceRegistry.hasPool(dataSourceId));

        mockMvc.perform(delete("/api/admin/jdbc-drivers/{id}", driverId)
                .header("Authorization", auth()))
            .andExpect(status().isOk());
        assertFalse(Files.exists(stored));
        Integer remainingFiles = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM plugin_file WHERE stored_path = ?",
            Integer.class,
            storedPath);
        assertEquals(0, remainingFiles);
    }

    @Test
    void dataSourceMasksPasswordAndChecksReferenceAndVersion() throws Exception {
        long h2DriverId = driverRepository.findByCode("h2")
            .orElseThrow(() -> new IllegalStateException("H2 builtin driver is missing"))
            .id();
        String name = "step2-security-" + UUID.randomUUID();
        String body = createDataSourceJson(name, h2DriverId, TARGET_URL, "sa", "top-secret-password");

        MvcResult created = mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasPassword").value(true))
            .andReturn();
        String responseBody = created.getResponse().getContentAsString();
        assertFalse(responseBody.contains("top-secret-password"));
        assertFalse(responseBody.contains("passwordCipher"));
        JsonNode createdJson = objectMapper.readTree(responseBody);
        long dataSourceId = Long.parseLong(createdJson.get("id").asText());

        mockMvc.perform(put("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":999,\"name\":\"should-conflict\"}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        mockMvc.perform(put("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0,\"name\":\"renamed-step2\",\"passwordAction\":\"KEEP\",\"password\":\"x\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(put("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0,\"name\":\"renamed-step2\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("renamed-step2"))
            .andExpect(jsonPath("$.version").value(1));

        MvcResult detail = mockMvc.perform(get("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("renamed-step2"))
            .andReturn();
        assertFalse(detail.getResponse().getContentAsString().contains("top-secret-password"));
        assertFalse(detail.getResponse().getContentAsString().contains("passwordCipher"));
        MvcResult list = mockMvc.perform(get("/api/admin/datasources")
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andReturn();
        assertFalse(list.getResponse().getContentAsString().contains("top-secret-password"));
        assertFalse(list.getResponse().getContentAsString().contains("passwordCipher"));

        String tokenHash = TokenUtil.sha256Hex("step2-token-" + UUID.randomUUID());
        jdbcTemplate.update(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json) VALUES (?, ?, 'json', ?, 'test', '[]', '[\"INSERT\"]')",
            "step2-reference-token",
            dataSourceId,
            tokenHash);
        mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("DATASOURCE_IN_USE"));
        jdbcTemplate.update("DELETE FROM api_token WHERE token_hash = ?", tokenHash);

        mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk());
        mockMvc.perform(delete("/api/admin/jdbc-drivers/{id}", h2DriverId)
                .header("Authorization", auth()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("BUILTIN_DRIVER"));

        mockMvc.perform(post("/api/admin/datasources/test")
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "driverId", h2DriverId,
                    "jdbcUrl", TARGET_URL,
                    "username", "sa",
                    "password", ""))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.productName").value("H2"));
    }

    private void createH2TableUsingLoadedDriver(long driverId) throws Exception {
        // H2 keeps in-memory databases per driver class loader; create the test table
        // through the uploaded driver, the same loader used by the data source.
        Driver driver = driverRegistry.getDriver(driverId);
        assertNotSame(org.h2.Driver.class.getClassLoader(), driver.getClass().getClassLoader());
        Properties properties = new Properties();
        properties.setProperty("user", "sa");
        properties.setProperty("password", "");
        try (Connection connection = driver.connect(TARGET_URL, properties);
             Statement statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE IF NOT EXISTS STEP2_TEST (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    NAME VARCHAR(100),
                    SCORE DECIMAL(10, 2)
                )
                """);
            statement.execute("DELETE FROM STEP2_TEST");
        }
    }

    private String auth() {
        return "Bearer " + adminToken;
    }

    private String createDataSourceJson(
        String name,
        long driverId,
        String jdbcUrl,
        String username,
        String password
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("driverId", driverId);
        body.put("jdbcUrl", jdbcUrl);
        body.put("username", username);
        body.put("password", password);
        body.put("writePolicy", "REQUIRE_TRANSACTION");
        body.put("poolMax", 5);
        body.put("poolMin", 0);
        body.put("maxConcurrency", 5);
        body.put("connectionTimeoutMs", 3000);
        body.put("enabled", true);
        return objectMapper.writeValueAsString(body);
    }
}
