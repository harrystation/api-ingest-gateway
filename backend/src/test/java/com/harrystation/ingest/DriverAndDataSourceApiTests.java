package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TokenUtil;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRegistry;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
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

    @Autowired
    private DataSourceRepository dataSourceRepository;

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
            statement.execute("INSERT INTO STEP2_TEST (ID, NAME, SCORE) VALUES (1, 'before', 1.0)");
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

    @Test
    void metadataUsesExactSchemaAndTableNames() throws Exception {
        long h2DriverId = h2DriverId();
        executeTarget("CREATE SCHEMA IF NOT EXISTS META_A");
        executeTarget("CREATE SCHEMA IF NOT EXISTS METAXA");
        executeTarget("DROP TABLE IF EXISTS META_A.AI_SCORE");
        executeTarget("DROP TABLE IF EXISTS META_A.AIXSCORE");
        executeTarget("DROP TABLE IF EXISTS METAXA.AI_SCORE");
        executeTarget("CREATE TABLE META_A.AI_SCORE (ID INT, A_ONLY VARCHAR(10))");
        executeTarget("CREATE TABLE META_A.AIXSCORE (ID INT, X_ONLY VARCHAR(10))");
        executeTarget("CREATE TABLE METAXA.AI_SCORE (ID INT, OTHER_SCHEMA_ONLY VARCHAR(10))");
        long dataSourceId = createDataSourceViaApi(
            "step2-metadata-" + UUID.randomUUID(),
            h2DriverId,
            TARGET_URL,
            "sa",
            "");
        try {
            MvcResult tablesResult = mockMvc.perform(get("/api/admin/datasources/{id}/tables", dataSourceId)
                    .param("schema", "META_A")
                    .header("Authorization", auth()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode tables = objectMapper.readTree(tablesResult.getResponse().getContentAsString()).get("tables");
            boolean foundScore = false;
            boolean foundWithoutUnderscore = false;
            for (JsonNode table : tables) {
                assertEquals("META_A", table.get("schema").asText());
                if ("AI_SCORE".equals(table.get("table").asText())) {
                    foundScore = true;
                }
                if ("AIXSCORE".equals(table.get("table").asText())) {
                    foundWithoutUnderscore = true;
                }
            }
            assertTrue(foundScore);
            assertTrue(foundWithoutUnderscore);

            MvcResult columnsResult = mockMvc.perform(
                    get("/api/admin/datasources/{id}/columns", dataSourceId)
                        .param("schema", "META_A")
                        .param("table", "AI_SCORE")
                        .header("Authorization", auth()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode columns = objectMapper.readTree(columnsResult.getResponse().getContentAsString()).get("columns");
            Set<String> names = new LinkedHashSet<>();
            for (JsonNode column : columns) {
                names.add(column.get("columnName").asText());
            }
            assertEquals(Set.of("ID", "A_ONLY"), names);
            assertFalse(names.contains("X_ONLY"));
            assertFalse(names.contains("OTHER_SCHEMA_ONLY"));
        } finally {
            mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                    .header("Authorization", auth()))
                .andExpect(status().isOk());
        }
    }

    @Test
    void jdbcUrlEmbeddedCredentialsAreRejectedAndLegacyResponsesMasked() throws Exception {
        long h2DriverId = h2DriverId();
        List<String> embeddedCredentials = List.of(
            "jdbc:mysql://user:top-secret@127.0.0.1:3306/demo?useSSL=false",
            "jdbc:h2:mem:step2_url;PASSWORD=top-secret",
            "jdbc:oracle:thin:scott/top-secret@127.0.0.1:1521/orcl");
        for (String url : embeddedCredentials) {
            MvcResult rejected = mockMvc.perform(post("/api/admin/datasources")
                    .header("Authorization", auth())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(createDataSourceJson(
                        "step2-url-" + UUID.randomUUID(),
                        h2DriverId,
                        url,
                        "sa",
                        "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andReturn();
            assertFalse(rejected.getResponse().getContentAsString().contains("top-secret"));
        }

        mockMvc.perform(post("/api/admin/datasources/test")
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "driverId", h2DriverId,
                    "jdbcUrl", "jdbc:h2:mem:step2_url_test;PASSWORD=top-secret",
                    "username", "sa",
                    "password", ""))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        long legacyId = dataSourceRepository.insert(new DataSourceRecord(
            null,
            "step2-legacy-url-" + UUID.randomUUID(),
            "h2",
            h2DriverId,
            "jdbc:mysql://user:legacy-secret@127.0.0.1:3306/demo?useSSL=false",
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
        try {
            MvcResult detail = mockMvc.perform(get("/api/admin/datasources/{id}", legacyId)
                    .header("Authorization", auth()))
                .andExpect(status().isOk())
                .andReturn();
            String responseBody = detail.getResponse().getContentAsString();
            assertFalse(responseBody.contains("legacy-secret"));
            assertTrue(objectMapper.readTree(responseBody).get("jdbcUrl").asText().contains("***@"));
            assertTrue(objectMapper.readTree(responseBody).get("jdbcUrlMasked").asBoolean());
        } finally {
            mockMvc.perform(delete("/api/admin/datasources/{id}", legacyId)
                    .header("Authorization", auth()))
                .andExpect(status().isOk());
        }
    }

    @Test
    void dataSourceUpdateKeepsInFlightLeaseOnOldPool() throws Exception {
        long h2DriverId = h2DriverId();
        long dataSourceId = createDataSourceViaApi(
            "step2-inflight-update-" + UUID.randomUUID(),
            h2DriverId,
            TARGET_URL,
            "sa",
            "");
        Connection lease = dataSourceRegistry.getConnection(dataSourceId);
        try {
            lease.setAutoCommit(false);
            try (Statement statement = lease.createStatement()) {
                assertEquals(
                    1,
                    statement.executeUpdate("UPDATE STEP2_TEST SET NAME = 'in-flight-update' WHERE ID = 1"));
            }
            mockMvc.perform(put("/api/admin/datasources/{id}", dataSourceId)
                    .header("Authorization", auth())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"version\":0,\"name\":\"renamed-with-lease\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
            assertTrue(dataSourceRegistry.retiredPoolCount() >= 1);
            lease.commit();
        } finally {
            lease.close();
        }
        waitUntil(() -> dataSourceRegistry.retiredPoolCount() == 0);
        assertEquals("in-flight-update", queryStep2Name(dataSourceId));
        mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk());
    }

    @Test
    void failedReplacementPoolKeepsOldPoolAndDatabaseRecord() throws Exception {
        long h2DriverId = h2DriverId();
        UploadedDriver broken = uploadH2Driver("broken-h2.jar");
        Files.delete(Path.of(broken.storedPath()));
        long dataSourceId = createDataSourceViaApi(
            "step2-broken-replacement-" + UUID.randomUUID(),
            h2DriverId,
            TARGET_URL,
            "sa",
            "");
        Connection lease = dataSourceRegistry.getConnection(dataSourceId);
        try {
            lease.setAutoCommit(false);
            try (Statement statement = lease.createStatement()) {
                assertEquals(
                    1,
                    statement.executeUpdate("UPDATE STEP2_TEST SET NAME = 'before-broken-replacement' WHERE ID = 1"));
            }
            mockMvc.perform(put("/api/admin/datasources/{id}", dataSourceId)
                    .header("Authorization", auth())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"version\":0,\"driverId\":" + broken.id() + "}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("DRIVER_LOAD_FAILED"));
            lease.commit();
        } finally {
            lease.close();
        }
        mockMvc.perform(get("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.driverId").value(Long.toString(h2DriverId)))
            .andExpect(jsonPath("$.version").value(0));
        assertEquals("before-broken-replacement", queryStep2Name(dataSourceId));

        mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk());
        mockMvc.perform(delete("/api/admin/jdbc-drivers/{id}", broken.id())
                .header("Authorization", auth()))
            .andExpect(status().isOk());
    }

    @Test
    void driverDisableWaitsForInFlightLeaseBeforeClosingPoolAndLoader() throws Exception {
        UploadedDriver uploaded = uploadH2Driver("disable-h2.jar");
        createH2TableUsingLoadedDriver(uploaded.id());
        long dataSourceId = createDataSourceViaApi(
            "step2-inflight-disable-" + UUID.randomUUID(),
            uploaded.id(),
            TARGET_URL,
            "sa",
            "");
        Connection lease = dataSourceRegistry.getConnection(dataSourceId);
        try {
            lease.setAutoCommit(false);
            try (Statement statement = lease.createStatement()) {
                assertEquals(
                    1,
                    statement.executeUpdate("UPDATE STEP2_TEST SET NAME = 'in-flight-disable' WHERE ID = 1"));
            }
            mockMvc.perform(put("/api/admin/jdbc-drivers/{id}", uploaded.id())
                    .header("Authorization", auth())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
            assertTrue(dataSourceRegistry.retiredPoolCount() >= 1);
            assertTrue(driverRegistry.isLoaded(uploaded.id()));
            lease.commit();
        } finally {
            lease.close();
        }
        waitUntil(() -> dataSourceRegistry.retiredPoolCount() == 0
            && !driverRegistry.isLoaded(uploaded.id()));
        ApiException disabled = assertThrows(
            ApiException.class,
            () -> dataSourceRegistry.getConnection(dataSourceId));
        assertEquals("DRIVER_DISABLED", disabled.getCode());

        mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", auth()))
            .andExpect(status().isOk());
        mockMvc.perform(delete("/api/admin/jdbc-drivers/{id}", uploaded.id())
                .header("Authorization", auth()))
            .andExpect(status().isOk());
        assertFalse(Files.exists(Path.of(uploaded.storedPath())));
    }

    private long h2DriverId() {
        return driverRepository.findByCode("h2")
            .orElseThrow(() -> new IllegalStateException("H2 builtin driver is missing"))
            .id();
    }

    private long createDataSourceViaApi(
        String name,
        long driverId,
        String jdbcUrl,
        String username,
        String password
    ) throws Exception {
        MvcResult created = mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", auth())
                .contentType(MediaType.APPLICATION_JSON)
                .content(createDataSourceJson(name, driverId, jdbcUrl, username, password)))
            .andExpect(status().isOk())
            .andReturn();
        return Long.parseLong(objectMapper.readTree(created.getResponse().getContentAsString())
            .get("id").asText());
    }

    private UploadedDriver uploadH2Driver(String originalName) throws Exception {
        String code = "h2u" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        Path h2Jar = Path.of(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        MockMultipartFile jar = new MockMultipartFile(
            "file",
            originalName,
            "application/java-archive",
            Files.readAllBytes(h2Jar));
        MvcResult upload = mockMvc.perform(multipart("/api/admin/jdbc-drivers/upload")
                .file(jar)
                .param("code", code)
                .param("name", "Step2 " + code)
                .param("driverClass", "org.h2.Driver")
                .param("versionLabel", "h2-test")
                .header("Authorization", auth()))
            .andExpect(status().isOk())
            .andReturn();
        long driverId = Long.parseLong(objectMapper.readTree(upload.getResponse().getContentAsString())
            .get("id").asText());
        String storedPath = jdbcTemplate.queryForObject(
            "SELECT f.stored_path FROM plugin_file f JOIN jdbc_driver d ON d.jar_file_id = f.id WHERE d.id = ?",
            String.class,
            driverId);
        return new UploadedDriver(driverId, storedPath);
    }

    private void executeTarget(String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(TARGET_URL, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private String queryStep2Name(long dataSourceId) throws Exception {
        try (Connection connection = dataSourceRegistry.getConnection(dataSourceId);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT NAME FROM STEP2_TEST WHERE ID = 1")) {
            assertTrue(resultSet.next());
            return resultSet.getString(1);
        }
    }

    private void waitUntil(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        assertTrue(condition.getAsBoolean(), "condition was not reached within 10 seconds");
    }

    private record UploadedDriver(long id, String storedPath) {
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
            statement.execute("INSERT INTO STEP2_TEST (ID, NAME, SCORE) VALUES (1, 'before', 1.0)");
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
