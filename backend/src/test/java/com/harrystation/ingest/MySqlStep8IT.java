package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Opt-in Step 8 acceptance: the metadata schema is a fresh MySQL database and
 * every business target schema is created and dropped by this test. All
 * management/data/log assertions travel through the HTTP stack; JDBC is only
 * used to create target tables, seed/check target rows and drop the target
 * schemas. The first ordered test changes the bootstrap admin password on
 * which the later ordered tests rely, so this class is meant to run against a
 * schema freshly created by scripts/verify-step8-mysql.ps1.
 */
@EnabledIfEnvironmentVariable(named = "MYSQL_STEP8_META_TEST", matches = "true")
@SpringBootTest
// Never dump MockMvc request bodies on failure: data source requests carry the target password.
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MySqlStep8IT {

    private static final String ADMIN_PASSWORD = "AdminPassword123!";
    private static final String USER_PASSWORD = "UserPassword123!";
    private static final String ALLOWED_ORIGIN = "http://127.0.0.1:3316";
    private static final String REGISTRATION_KEY = "auth.registration.enabled";
    private static final String RESPONSE_BYTES_KEY = "data.select.max-response-bytes";
    private static final int RESPONSE_BYTES_LIMIT = 512;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @Order(1)
    void adminFirstLoginForcedPasswordChangeRefreshCsrfOriginAndLogout() throws Exception {
        AuthTestSupport.Session first = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");
        assertTrue(first.user().get("mustChangePassword").asBoolean());

        String refreshCookie = cookieHeader(first, "refresh_token=");
        String csrfCookie = cookieHeader(first, "csrf_token=");
        assertNotNull(refreshCookie);
        assertNotNull(csrfCookie);
        assertTrue(refreshCookie.contains("HttpOnly"));
        assertTrue(refreshCookie.contains("SameSite=Strict"));
        assertTrue(refreshCookie.contains("Path=/api/auth"));
        assertFalse(csrfCookie.contains("HttpOnly"));
        assertTrue(csrfCookie.contains("SameSite=Strict"));
        assertTrue(csrfCookie.contains("Path=/"));

        mockMvc.perform(get("/api/auth/me").header("Authorization", first.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value("admin"))
            .andExpect(jsonPath("$.mustChangePassword").value(true));
        mockMvc.perform(get("/api/admin/settings").header("Authorization", first.bearer()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        mockMvc.perform(post("/api/auth/refresh").cookie(first.cookies()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(first.cookies())
                .header("X-CSRF-Token", first.csrfToken())
                .header("Origin", "http://evil.example"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORIGIN_FORBIDDEN"));

        MvcResult refreshed = mockMvc.perform(post("/api/auth/refresh")
                .cookie(first.cookies())
                .header("X-CSRF-Token", first.csrfToken())
                .header("Origin", ALLOWED_ORIGIN))
            .andExpect(status().isOk())
            .andReturn();
        String refreshedAccess = objectMapper
            .readTree(refreshed.getResponse().getContentAsString())
            .get("accessToken")
            .asText();

        mockMvc.perform(post("/api/auth/change-password")
                .header("Authorization", "Bearer " + refreshedAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of(
                    "oldPassword", "admin",
                    "newPassword", ADMIN_PASSWORD))))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/me").header("Authorization", first.bearer()))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("username", "admin", "password", "admin"))))
            .andExpect(status().isUnauthorized());

        AuthTestSupport.Session changed = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", ADMIN_PASSWORD);
        assertFalse(changed.user().get("mustChangePassword").asBoolean());
        mockMvc.perform(get("/api/admin/settings").header("Authorization", changed.bearer()))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/refresh")
                .cookie(changed.cookies())
                .header("X-CSRF-Token", changed.csrfToken())
                .header("Origin", ALLOWED_ORIGIN))
            .andExpect(status().isOk());

        AuthTestSupport.Session out = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", ADMIN_PASSWORD);
        MvcResult logout = mockMvc.perform(post("/api/auth/logout")
                .cookie(out.cookies())
                .header("X-CSRF-Token", out.csrfToken()))
            .andExpect(status().isOk())
            .andReturn();
        assertTrue(
            logout.getResponse().getHeaders("Set-Cookie").stream()
                .anyMatch(header -> header.startsWith("refresh_token=") && header.contains("Max-Age=0")));
        assertTrue(
            logout.getResponse().getHeaders("Set-Cookie").stream()
                .anyMatch(header -> header.startsWith("csrf_token=") && header.contains("Max-Age=0")));
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(out.cookies())
                .header("X-CSRF-Token", out.csrfToken()))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @Order(2)
    void registrationToggleAndUserCannotAccessAdminApis() throws Exception {
        AuthTestSupport.Session admin = admin();
        String original = settingValue(admin, REGISTRATION_KEY);
        String username = "s8reg" + suffix();
        try {
            updateSetting(admin, REGISTRATION_KEY, "false");
            mockMvc.perform(get("/api/auth/public-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registrationEnabled").value(false));
            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of("username", username, "password", USER_PASSWORD))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REGISTRATION_DISABLED"));

            updateSetting(admin, REGISTRATION_KEY, "true");
            mockMvc.perform(get("/api/auth/public-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registrationEnabled").value(true));

            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of(
                        "username", "s8inj" + suffix(),
                        "password", USER_PASSWORD,
                        "role", "ADMIN"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of("username", username, "password", USER_PASSWORD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(username))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.mustChangePassword").value(false));
            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of("username", username, "password", USER_PASSWORD))))
                .andExpect(status().isConflict());

            AuthTestSupport.Session user = AuthTestSupport.login(
                mockMvc, objectMapper, username, USER_PASSWORD);
            for (String path : List.of(
                "/api/admin/datasources",
                "/api/admin/tokens",
                "/api/admin/jdbc-drivers")) {
                mockMvc.perform(get(path).header("Authorization", user.bearer()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
            }
            mockMvc.perform(post("/api/admin/users")
                    .header("Authorization", user.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of(
                        "username", "s8blocked" + suffix(),
                        "password", USER_PASSWORD,
                        "role", "ADMIN",
                        "enabled", true))))
                .andExpect(status().isForbidden());
        } finally {
            updateSetting(admin, REGISTRATION_KEY, original);
            mockMvc.perform(get("/api/auth/public-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registrationEnabled")
                    .value(Boolean.parseBoolean(original)));
        }
    }

    @Test
    @Order(3)
    void uploadedDriverDetailAndMySqlDataSourceMetadata() throws Exception {
        AuthTestSupport.Session admin = admin();
        String schema = createSchema();
        try {
            String url = schemaJdbcUrl(schema);
            execute(url, """
                CREATE TABLE S8_META_ITEMS (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(64) NOT NULL UNIQUE,
                    NAME VARCHAR(255),
                    AMOUNT DECIMAL(12, 2)
                ) ENGINE=InnoDB
                """);

            String code = "s8h2" + suffix();
            Path h2Jar = Path.of(
                org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            assertTrue(Files.isRegularFile(h2Jar));
            MockMultipartFile jar = new MockMultipartFile(
                "file",
                "step8-h2.jar",
                "application/java-archive",
                Files.readAllBytes(h2Jar));
            MvcResult upload = mockMvc.perform(multipart("/api/admin/jdbc-drivers/upload")
                    .file(jar)
                    .param("code", code)
                    .param("name", "Step8 uploaded H2")
                    .param("driverClass", "org.h2.Driver")
                    .param("versionLabel", "h2-step8")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.builtin").value(false))
                .andExpect(jsonPath("$.driverClass").value("org.h2.Driver"))
                .andExpect(jsonPath("$.jarFileName").value("step8-h2.jar"))
                .andReturn();
            long uploadedDriverId = objectMapper
                .readTree(upload.getResponse().getContentAsString())
                .get("id")
                .asLong();
            mockMvc.perform(get("/api/admin/jdbc-drivers/{id}", uploadedDriverId)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(Long.toString(uploadedDriverId)))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.name").value("Step8 uploaded H2"))
                .andExpect(jsonPath("$.builtin").value(false))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.dataSourceCount").value(0));
            mockMvc.perform(delete("/api/admin/jdbc-drivers/{id}", uploadedDriverId)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk());

            long mysqlDriverId = mysqlDriverId(admin);
            Map<String, Object> connectionTest = new LinkedHashMap<>();
            connectionTest.put("driverId", mysqlDriverId);
            connectionTest.put("jdbcUrl", url);
            connectionTest.put("username", requiredEnv("MYSQL_USER"));
            connectionTest.put("password", requiredEnv("MYSQL_PASSWORD"));
            connectionTest.put("connectionTimeoutMs", 5000);
            mockMvc.perform(post("/api/admin/datasources/test")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(connectionTest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.productName").value("MySQL"));

            long dataSourceId = createDataSource(
                admin,
                mysqlDriverId,
                "step8-metadata-" + suffix(),
                url,
                "REQUIRE_TRANSACTION");
            mockMvc.perform(get("/api/admin/datasources/{id}", dataSourceId)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.driverCode").value("mysql"))
                .andExpect(jsonPath("$.writePolicy").value("REQUIRE_TRANSACTION"))
                .andExpect(jsonPath("$.enabled").value(true));
            mockMvc.perform(post("/api/admin/datasources/{id}/test", dataSourceId)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.productName").value("MySQL"));

            MvcResult tablesResult = mockMvc.perform(
                    get("/api/admin/datasources/{id}/tables", dataSourceId)
                        .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.truncated").value(false))
                .andReturn();
            assertTrue(hasTable(
                objectMapper.readTree(tablesResult.getResponse().getContentAsString()).get("tables"),
                "S8_META_ITEMS"));
            MvcResult columnsResult = mockMvc.perform(
                    get("/api/admin/datasources/{id}/columns", dataSourceId)
                        .param("table", "S8_META_ITEMS")
                        .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode columns = objectMapper
                .readTree(columnsResult.getResponse().getContentAsString())
                .get("columns");
            assertTrue(hasColumn(columns, "ID"));
            assertTrue(hasColumn(columns, "CODE"));
            assertTrue(hasColumn(columns, "NAME"));
            assertTrue(hasColumn(columns, "AMOUNT"));
        } finally {
            dropSchema(schema);
        }
    }

    @Test
    @Order(4)
    void tokenCreateAllowedOperationsRotateAndRevoke() throws Exception {
        AuthTestSupport.Session admin = admin();
        String schema = createSchema();
        try {
            String url = schemaJdbcUrl(schema);
            execute(url, """
                CREATE TABLE S8_TOKEN_ITEMS (
                    ID BIGINT PRIMARY KEY,
                    CODE VARCHAR(32) NOT NULL,
                    NAME VARCHAR(64)
                ) ENGINE=InnoDB
                """);
            execute(url, "INSERT INTO S8_TOKEN_ITEMS (ID, CODE, NAME) VALUES (1, 'A', 'alpha')");

            long dataSourceId = createDataSource(
                admin, mysqlDriverId(admin), "step8-token-" + suffix(), url, "REQUIRE_TRANSACTION");
            JsonNode created = createToken(
                admin,
                "step8-token-" + suffix(),
                dataSourceId,
                List.of(tableIdentity(null, null, "S8_TOKEN_ITEMS")),
                List.of("SELECT"));
            String rawToken = created.get("token").asText();
            String tokenId = created.get("tokenInfo").get("id").asText();
            assertTrue(rawToken.startsWith("igt_"));
            assertFalse(rawToken.equals(created.get("tokenInfo").get("tokenPrefix").asText()));

            MvcResult detail = mockMvc.perform(get("/api/admin/tokens/{id}", tokenId)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenPrefix").isString())
                .andReturn();
            assertFalse(detail.getResponse().getContentAsString().contains(rawToken));

            String selectReq = "s8-token-select-" + suffix();
            dispatch(startAsync(rawToken, selectRequest(
                    selectReq, "S8_TOKEN_ITEMS", null, List.of("CODE", "NAME"),
                    List.of(whereEq("CODE", "A")), null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value(selectReq))
                .andExpect(jsonPath("$.data.rows[0].NAME").value("alpha"));
            dispatch(startAsync(rawToken, updateRequest(
                    "s8-token-update-" + suffix(), "S8_TOKEN_ITEMS",
                    Map.of("NAME", "changed"), List.of(whereEq("CODE", "A")))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
            dispatch(startAsync(rawToken, deleteRequest(
                    "s8-token-delete-" + suffix(), "S8_TOKEN_ITEMS",
                    List.of(whereEq("CODE", "A")))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

            MvcResult rotatedResult = mockMvc.perform(
                    post("/api/admin/tokens/{id}/rotate", tokenId)
                        .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode rotated = objectMapper
                .readTree(rotatedResult.getResponse().getContentAsString());
            String rotatedToken = rotated.get("token").asText();
            String rotatedId = rotated.get("tokenInfo").get("id").asText();
            assertFalse(tokenId.equals(rotatedId));
            assertFalse(rawToken.equals(rotatedToken));

            postDataDirect(rawToken, selectRequest(
                    "s8-token-old-" + suffix(), "S8_TOKEN_ITEMS", null, List.of("CODE"),
                    List.of(whereEq("CODE", "A")), null))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
            dispatch(startAsync(rotatedToken, selectRequest(
                    "s8-token-rotated-" + suffix(), "S8_TOKEN_ITEMS", null, List.of("CODE", "NAME"),
                    List.of(whereEq("CODE", "A")), null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows[0].NAME").value("alpha"));
            mockMvc.perform(get("/api/admin/tokens/{id}", tokenId)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revoked").value(true));

            mockMvc.perform(delete("/api/admin/tokens/{id}", rotatedId)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk());
            mockMvc.perform(get("/api/admin/tokens/{id}", rotatedId)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revoked").value(true));
            postDataDirect(rotatedToken, selectRequest(
                    "s8-token-revoked-" + suffix(), "S8_TOKEN_ITEMS", null, List.of("CODE"),
                    List.of(whereEq("CODE", "A")), null))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        } finally {
            dropSchema(schema);
        }
    }

    @Test
    @Order(5)
    void crossTableAndCrossSchemaAuthorizationIsolation() throws Exception {
        AuthTestSupport.Session admin = admin();
        String schemaA = createSchema();
        String schemaB = null;
        try {
            schemaB = createSchema();
            String urlA = schemaJdbcUrl(schemaA);
            String urlB = schemaJdbcUrl(schemaB);
            execute(urlA, """
                CREATE TABLE S8_ISOLATION (
                    ID INT PRIMARY KEY,
                    MARK VARCHAR(32)
                ) ENGINE=InnoDB
                """);
            execute(urlA, """
                CREATE TABLE S8_OTHER (
                    ID INT PRIMARY KEY,
                    MARK VARCHAR(32)
                ) ENGINE=InnoDB
                """);
            execute(urlB, """
                CREATE TABLE S8_ISOLATION (
                    ID INT PRIMARY KEY,
                    MARK VARCHAR(32)
                ) ENGINE=InnoDB
                """);
            execute(urlA, "INSERT INTO S8_ISOLATION (ID, MARK) VALUES (1, 'A')");
            execute(urlA, "INSERT INTO S8_OTHER (ID, MARK) VALUES (1, 'OTHER')");
            execute(urlB, "INSERT INTO S8_ISOLATION (ID, MARK) VALUES (1, 'B')");

            long dataSourceId = createDataSource(
                admin, mysqlDriverId(admin), "step8-isolation-" + suffix(), urlA, "REQUIRE_TRANSACTION");
            JsonNode defaultToken = createToken(
                admin,
                "step8-isolation-a-" + suffix(),
                dataSourceId,
                List.of(tableIdentity(null, null, "S8_ISOLATION")),
                List.of("SELECT", "INSERT"));
            String tokenA = defaultToken.get("token").asText();

            dispatch(startAsync(tokenA, selectRequest(
                    "s8-iso-default-" + suffix(), "S8_ISOLATION", null, List.of("ID", "MARK"),
                    null, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows[0].MARK").value("A"));
            dispatch(startAsync(tokenA, selectRequest(
                    "s8-iso-other-schema-" + suffix(), "S8_ISOLATION", schemaB,
                    List.of("ID", "MARK"), null, null)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
            dispatch(startAsync(tokenA, selectRequest(
                    "s8-iso-other-table-" + suffix(), "S8_OTHER", null,
                    List.of("ID", "MARK"), null, null)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
            dispatch(startAsync(tokenA, insertRequest(
                    "s8-iso-cross-write-" + suffix(), "S8_ISOLATION", schemaB,
                    List.of(Map.of("ID", 2, "MARK", "must-not-write")))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
            assertEquals(
                0,
                scalarInt(urlB, "SELECT COUNT(*) FROM S8_ISOLATION WHERE ID = ?", 2));

            JsonNode otherSchemaToken = createToken(
                admin,
                "step8-isolation-b-" + suffix(),
                dataSourceId,
                List.of(tableIdentity(schemaB, null, "S8_ISOLATION")),
                List.of("SELECT"));
            String tokenB = otherSchemaToken.get("token").asText();
            dispatch(startAsync(tokenB, selectRequest(
                    "s8-iso-explicit-" + suffix(), "S8_ISOLATION", schemaB,
                    List.of("ID", "MARK"), null, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows[0].MARK").value("B"));
            dispatch(startAsync(tokenB, selectRequest(
                    "s8-iso-reverse-" + suffix(), "S8_ISOLATION", null,
                    List.of("ID", "MARK"), null, null)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        } finally {
            try {
                if (schemaB != null) {
                    dropSchema(schemaB);
                }
            } finally {
                dropSchema(schemaA);
            }
        }
    }

    @Test
    @Order(6)
    void insertSelectAndAdminDataCallLogsOnInnoDb() throws Exception {
        AuthTestSupport.Session admin = admin();
        String schema = createSchema();
        try {
            String url = schemaJdbcUrl(schema);
            execute(url, """
                CREATE TABLE S8_DATA_ITEMS (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(64) NOT NULL UNIQUE,
                    NAME VARCHAR(4000),
                    AMOUNT DECIMAL(12, 2),
                    BIG_VALUE BIGINT,
                    CREATED_DATE DATE,
                    CREATED_AT DATETIME
                ) ENGINE=InnoDB
                """);
            execute(url, """
                INSERT INTO S8_DATA_ITEMS (CODE, NAME, AMOUNT, BIG_VALUE, CREATED_DATE, CREATED_AT)
                VALUES ('A', 'alpha', 123.45, 9007199254740993, '2026-12-22', '2026-12-22 10:20:30')
                """);
            execute(url, "INSERT INTO S8_DATA_ITEMS (CODE, NAME, AMOUNT, BIG_VALUE) VALUES ('B', 'beta', 2.00, 5)");
            execute(url, "INSERT INTO S8_DATA_ITEMS (CODE, NAME, AMOUNT, BIG_VALUE) VALUES ('C', 'gamma', 3.00, 6)");
            execute(url, "INSERT INTO S8_DATA_ITEMS (CODE, NAME, AMOUNT, BIG_VALUE) VALUES ('HUGE', '"
                + "x".repeat(4000) + "', 4.00, 7)");

            long dataSourceId = createDataSource(
                admin, mysqlDriverId(admin), "step8-data-" + suffix(), url, "REQUIRE_TRANSACTION");
            JsonNode token = createToken(
                admin,
                "step8-data-" + suffix(),
                dataSourceId,
                List.of(tableIdentity(null, null, "S8_DATA_ITEMS")),
                List.of("SELECT", "INSERT"));
            String rawToken = token.get("token").asText();

            String singleReq = "s8-insert-single-" + suffix();
            dispatch(startAsync(rawToken, insertRequest(
                    singleReq, "S8_DATA_ITEMS",
                    List.of(Map.of("CODE", "S1", "NAME", "single", "AMOUNT", "1.10")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operation").value("INSERT"))
                .andExpect(jsonPath("$.data.inputRows").value(1))
                .andExpect(jsonPath("$.data.affectedRows").value(1))
                .andExpect(jsonPath("$.data.transactional").value(true));

            String multiReq = "s8-insert-multi-" + suffix();
            dispatch(startAsync(rawToken, insertRequest(
                    multiReq,
                    "S8_DATA_ITEMS",
                    List.of(
                        Map.of("CODE", "M1", "NAME", "m-one"),
                        Map.of("CODE", "M2", "NAME", "m-two")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inputRows").value(2))
                .andExpect(jsonPath("$.data.affectedRows").value(2))
                .andExpect(jsonPath("$.data.transactional").value(true));

            String rollbackReq = "s8-insert-rollback-" + suffix();
            dispatch(startAsync(rawToken, insertRequest(
                    rollbackReq,
                    "S8_DATA_ITEMS",
                    List.of(
                        Map.of("CODE", "DUP", "NAME", "one"),
                        Map.of("CODE", "DUP", "NAME", "two")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TARGET_CONSTRAINT_VIOLATION"))
                .andExpect(jsonPath("$.requestId").value(rollbackReq));
            assertEquals(
                0,
                scalarInt(url, "SELECT COUNT(*) FROM S8_DATA_ITEMS WHERE CODE = ?", "DUP"));
            assertEquals(7, scalarInt(url, "SELECT COUNT(*) FROM S8_DATA_ITEMS"));

            String typesReq = "s8-select-types-" + suffix();
            dispatch(startAsync(rawToken, selectRequest(
                    typesReq, "S8_DATA_ITEMS", null,
                    List.of("CODE", "NAME", "AMOUNT", "BIG_VALUE", "CREATED_DATE", "CREATED_AT"),
                    List.of(whereEq("CODE", "A")), null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.returnedRows").value(1))
                .andExpect(jsonPath("$.data.truncated").value(false))
                .andExpect(jsonPath("$.data.rows[0].CODE").value("A"))
                .andExpect(jsonPath("$.data.rows[0].NAME").value("alpha"))
                .andExpect(jsonPath("$.data.rows[0].AMOUNT").value("123.45"))
                .andExpect(jsonPath("$.data.rows[0].BIG_VALUE").value("9007199254740993"))
                .andExpect(jsonPath("$.data.rows[0].CREATED_DATE").value("2026-12-22"))
                .andExpect(jsonPath("$.data.rows[0].CREATED_AT").value("2026-12-22T10:20:30"));

            dispatch(startAsync(rawToken, selectRequest(
                    "s8-select-limit-" + suffix(), "S8_DATA_ITEMS", null,
                    List.of("CODE"), null, 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.returnedRows").value(2))
                .andExpect(jsonPath("$.data.rows.length()").value(2))
                .andExpect(jsonPath("$.data.truncated").value(true));

            dispatch(startAsync(rawToken, selectRequest(
                    "s8-select-empty-" + suffix(), "S8_DATA_ITEMS", null,
                    List.of("CODE"), List.of(whereEq("CODE", "missing")), null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.returnedRows").value(0))
                .andExpect(jsonPath("$.data.rows.length()").value(0))
                .andExpect(jsonPath("$.data.truncated").value(false));

            String originalResponseBytes = settingValue(admin, RESPONSE_BYTES_KEY);
            String oversizedReq = "s8-select-oversized-" + suffix();
            try {
                updateSetting(admin, RESPONSE_BYTES_KEY, Integer.toString(RESPONSE_BYTES_LIMIT));
                dispatch(startAsync(rawToken, selectRequest(
                        oversizedReq, "S8_DATA_ITEMS", null,
                        List.of("CODE", "NAME"), List.of(whereEq("CODE", "HUGE")), null)))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("RESPONSE_TOO_LARGE"));
            } finally {
                updateSetting(admin, RESPONSE_BYTES_KEY, originalResponseBytes);
            }
            dispatch(startAsync(rawToken, selectRequest(
                    "s8-select-after-restore-" + suffix(), "S8_DATA_ITEMS", null,
                    List.of("CODE"), List.of(whereEq("CODE", "A")), null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows[0].CODE").value("A"));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("requestId", singleReq)
                    .param("operation", "INSERT")
                    .param("status", "SUCCESS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].requestId").value(singleReq))
                .andExpect(jsonPath("$.items[0].operation").value("INSERT"))
                .andExpect(jsonPath("$.items[0].status").value("SUCCESS"))
                .andExpect(jsonPath("$.items[0].tableName").value("S8_DATA_ITEMS"))
                .andExpect(jsonPath("$.items[0].inputRows").value(1))
                .andExpect(jsonPath("$.items[0].affectedRows").value(1))
                .andExpect(jsonPath("$.items[0].transactional").value(true));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("requestId", rollbackReq)
                    .param("operation", "INSERT")
                    .param("status", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].errorCode")
                    .value("TARGET_CONSTRAINT_VIOLATION"))
                .andExpect(jsonPath("$.items[0].sqlState").isString())
                .andExpect(jsonPath("$.items[0].safeErrorMessage").isString());

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("requestId", typesReq)
                    .param("operation", "SELECT")
                    .param("status", "SUCCESS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].operation").value("SELECT"))
                .andExpect(jsonPath("$.items[0].returnedRows").value(1));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("requestId", oversizedReq)
                    .param("status", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].errorCode").value("RESPONSE_TOO_LARGE"));
        } finally {
            dropSchema(schema);
        }
    }

    @Test
    @Order(7)
    void updateDeleteRulesOnInnoDb() throws Exception {
        AuthTestSupport.Session admin = admin();
        String schema = createSchema();
        try {
            String url = schemaJdbcUrl(schema);
            execute(url, """
                CREATE TABLE S8_MUTATE (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(64) NOT NULL UNIQUE,
                    NAME VARCHAR(255),
                    AMOUNT DECIMAL(12, 2)
                ) ENGINE=InnoDB
                """);
            execute(url, """
                INSERT INTO S8_MUTATE (CODE, NAME, AMOUNT) VALUES
                    ('A', 'alpha', 1.00),
                    ('B', 'beta', 2.00),
                    ('C', 'gamma', 3.00),
                    ('D', 'delta', 4.00)
                """);

            long dataSourceId = createDataSource(
                admin, mysqlDriverId(admin), "step8-mutate-" + suffix(), url, "REQUIRE_TRANSACTION");
            JsonNode token = createToken(
                admin,
                "step8-mutate-" + suffix(),
                dataSourceId,
                List.of(tableIdentity(null, null, "S8_MUTATE")),
                List.of("SELECT", "UPDATE", "DELETE"));
            String rawToken = token.get("token").asText();

            dispatch(startAsync(rawToken, updateRequest(
                    "s8-update-multi-" + suffix(), "S8_MUTATE",
                    Map.of("NAME", "batch-updated"),
                    List.of(whereIn("CODE", List.of("A", "B"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operation").value("UPDATE"))
                .andExpect(jsonPath("$.data.affectedRows").value(2))
                .andExpect(jsonPath("$.data.affectedRowsReliable").value(true))
                .andExpect(jsonPath("$.data.transactional").value(true));
            assertEquals(
                2,
                scalarInt(url, "SELECT COUNT(*) FROM S8_MUTATE WHERE NAME = ?", "batch-updated"));

            dispatch(startAsync(rawToken, updateRequest(
                    "s8-update-zero-" + suffix(), "S8_MUTATE",
                    Map.of("NAME", "nobody"),
                    List.of(whereEq("CODE", "missing")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affectedRows").value(0))
                .andExpect(jsonPath("$.data.transactional").value(true));

            dispatch(startAsync(rawToken, deleteRequest(
                    "s8-delete-multi-" + suffix(), "S8_MUTATE",
                    List.of(whereIn("CODE", List.of("C", "D"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operation").value("DELETE"))
                .andExpect(jsonPath("$.data.affectedRows").value(2))
                .andExpect(jsonPath("$.data.transactional").value(true));
            assertEquals(2, scalarInt(url, "SELECT COUNT(*) FROM S8_MUTATE"));

            dispatch(startAsync(rawToken, deleteRequest(
                    "s8-delete-zero-" + suffix(), "S8_MUTATE",
                    List.of(whereEq("CODE", "missing")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affectedRows").value(0));

            String missingWhereUpdateReq = "s8-update-nowhere-" + suffix();
            dispatch(startAsync(rawToken, updateRequest(
                    missingWhereUpdateReq, "S8_MUTATE",
                    Map.of("NAME", "changed"), null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WHERE_REQUIRED"));
            dispatch(startAsync(rawToken, updateRequest(
                    "s8-update-empty-where-" + suffix(), "S8_MUTATE",
                    Map.of("NAME", "changed"), List.of())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WHERE_REQUIRED"));
            dispatch(startAsync(rawToken, deleteRequest(
                    "s8-delete-nowhere-" + suffix(), "S8_MUTATE", null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WHERE_REQUIRED"));
            dispatch(startAsync(rawToken, deleteRequest(
                    "s8-delete-empty-where-" + suffix(), "S8_MUTATE", List.of())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WHERE_REQUIRED"));
            assertEquals(2, scalarInt(url, "SELECT COUNT(*) FROM S8_MUTATE"));
            assertEquals(
                0,
                scalarInt(url, "SELECT COUNT(*) FROM S8_MUTATE WHERE NAME = ?", "changed"));

            dispatch(startAsync(rawToken, updateRequest(
                    "s8-update-pk-" + suffix(), "S8_MUTATE",
                    Map.of("ID", 99), List.of(whereEq("CODE", "A")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("主键列不可修改: ID"));
            assertEquals(
                0,
                scalarInt(url, "SELECT COUNT(*) FROM S8_MUTATE WHERE CODE = ? AND ID = ?", "A", 99));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("requestId", missingWhereUpdateReq)
                    .param("operation", "UPDATE")
                    .param("status", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].errorCode").value("WHERE_REQUIRED"));
        } finally {
            dropSchema(schema);
        }
    }

    @Test
    @Order(8)
    void innodbAndMyIsamExplicitPolicies() throws Exception {
        AuthTestSupport.Session admin = admin();
        String schema = createSchema();
        try {
            String url = schemaJdbcUrl(schema);
            execute(url, """
                CREATE TABLE S8_INNODB (
                    ID INT PRIMARY KEY,
                    NAME VARCHAR(64)
                ) ENGINE=InnoDB
                """);
            execute(url, """
                CREATE TABLE S8_MYISAM (
                    ID INT PRIMARY KEY,
                    NAME VARCHAR(64)
                ) ENGINE=MyISAM
                """);
            execute(url, "INSERT INTO S8_INNODB (ID, NAME) VALUES (1, 'innodb-old')");
            execute(url, "INSERT INTO S8_MYISAM (ID, NAME) VALUES (1, 'old-x'), (2, 'old-y')");

            long requiredSource = createDataSource(
                admin, mysqlDriverId(admin), "step8-required-" + suffix(), url, "REQUIRE_TRANSACTION");
            JsonNode requiredToken = createToken(
                admin,
                "step8-required-" + suffix(),
                requiredSource,
                List.of(
                    tableIdentity(null, null, "S8_INNODB"),
                    tableIdentity(null, null, "S8_MYISAM")),
                List.of("SELECT", "UPDATE", "INSERT"));
            String requireRaw = requiredToken.get("token").asText();

            dispatch(startAsync(requireRaw, updateRequest(
                    "s8-myisam-blocked-" + suffix(), "S8_MYISAM",
                    Map.of("NAME", "blocked"), List.of(whereIn("ID", List.of(1, 2))))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("TRANSACTION_UNSUPPORTED"));
            assertEquals("old-x", scalarString(url, "SELECT NAME FROM S8_MYISAM WHERE ID = ?", 1));
            assertEquals("old-y", scalarString(url, "SELECT NAME FROM S8_MYISAM WHERE ID = ?", 2));

            dispatch(startAsync(requireRaw, updateRequest(
                    "s8-innodb-update-" + suffix(), "S8_INNODB",
                    Map.of("NAME", "innodb-new"), List.of(whereEq("ID", 1)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affectedRows").value(1))
                .andExpect(jsonPath("$.data.transactional").value(true));
            assertEquals(
                "innodb-new",
                scalarString(url, "SELECT NAME FROM S8_INNODB WHERE ID = ?", 1));

            long nonTransactionalSource = createDataSource(
                admin,
                mysqlDriverId(admin),
                "step8-nontx-" + suffix(),
                url,
                "ALLOW_NON_TRANSACTIONAL");
            JsonNode nonTransactionalToken = createToken(
                admin,
                "step8-nontx-" + suffix(),
                nonTransactionalSource,
                List.of(tableIdentity(null, null, "S8_MYISAM")),
                List.of("INSERT", "UPDATE", "DELETE"));
            String nonTxRaw = nonTransactionalToken.get("token").asText();

            dispatch(startAsync(nonTxRaw, insertRequest(
                    "s8-myisam-single-" + suffix(), "S8_MYISAM",
                    List.of(Map.of("ID", 3, "NAME", "single")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affectedRows").value(1))
                .andExpect(jsonPath("$.data.affectedRowsReliable").value(true))
                .andExpect(jsonPath("$.data.transactional").value(false));
            assertEquals(3, scalarInt(url, "SELECT COUNT(*) FROM S8_MYISAM"));

            dispatch(startAsync(nonTxRaw, insertRequest(
                    "s8-myisam-multi-insert-" + suffix(), "S8_MYISAM",
                    List.of(
                        Map.of("ID", 4, "NAME", "four"),
                        Map.of("ID", 5, "NAME", "five")))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ATOMIC_BATCH_UNSUPPORTED"));
            assertEquals(3, scalarInt(url, "SELECT COUNT(*) FROM S8_MYISAM"));

            dispatch(startAsync(nonTxRaw, updateRequest(
                    "s8-myisam-multi-update-" + suffix(), "S8_MYISAM",
                    Map.of("NAME", "bulk"), List.of(whereIn("ID", List.of(1, 2))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affectedRows").value(2))
                .andExpect(jsonPath("$.data.affectedRowsReliable").value(true))
                .andExpect(jsonPath("$.data.transactional").value(false));
            assertEquals(
                2,
                scalarInt(url, "SELECT COUNT(*) FROM S8_MYISAM WHERE NAME = ?", "bulk"));

            dispatch(startAsync(nonTxRaw, deleteRequest(
                    "s8-myisam-multi-delete-" + suffix(), "S8_MYISAM",
                    List.of(whereIn("ID", List.of(1, 2))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.affectedRows").value(2))
                .andExpect(jsonPath("$.data.transactional").value(false));
            assertEquals(1, scalarInt(url, "SELECT COUNT(*) FROM S8_MYISAM"));
            assertEquals(3, scalarInt(url, "SELECT ID FROM S8_MYISAM"));
        } finally {
            dropSchema(schema);
        }
    }

    @Test
    @Order(9)
    void legacyInsertContractAndLegacyIngestLogQueries() throws Exception {
        AuthTestSupport.Session admin = admin();
        String schema = createSchema();
        try {
            String url = schemaJdbcUrl(schema);
            execute(url, """
                CREATE TABLE S8_LEGACY (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(64) NOT NULL UNIQUE,
                    NAME VARCHAR(200),
                    AMOUNT DECIMAL(12, 2)
                ) ENGINE=InnoDB
                """);
            long dataSourceId = createDataSource(
                admin, mysqlDriverId(admin), "step8-legacy-" + suffix(), url, "REQUIRE_TRANSACTION");
            JsonNode apiKey = createApiKey(
                admin, "step8-legacy-" + suffix(), dataSourceId, List.of("S8_LEGACY"));
            String rawKey = apiKey.get("key").asText();
            long apiKeyId = apiKey.get("id").asLong();

            String objectReq = "s8-legacy-object-" + suffix();
            dispatch(startLegacy(rawKey, legacyBody(
                    objectReq,
                    Map.of("CODE", "O1", "NAME", "object", "AMOUNT", "1.25"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("ok"))
                .andExpect(jsonPath("$.requestId").value(objectReq))
                .andExpect(jsonPath("$.table").value("S8_LEGACY"))
                .andExpect(jsonPath("$.rows").value(1))
                .andExpect(jsonPath("$.affected").value(1));

            dispatch(startLegacy(rawKey, legacyBody(
                    "s8-legacy-array-" + suffix(),
                    List.of(
                        Map.of("CODE", "A1", "NAME", "array-one", "AMOUNT", "0.50"),
                        Map.of("CODE", "A2", "NAME", "array-two", "AMOUNT", "0.75")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.rows").value(2))
                .andExpect(jsonPath("$.affected").value(2));

            dispatch(startLegacy(rawKey, legacyBody(
                    "s8-legacy-mixed-" + suffix(),
                    List.of(
                        Map.of("CODE", "M1", "NAME", "one"),
                        Map.of("CODE", "M2", "NAME", "two", "AMOUNT", "3.00")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.rows").value(2))
                .andExpect(jsonPath("$.affected").value(2));
            assertEquals(5, scalarInt(url, "SELECT COUNT(*) FROM S8_LEGACY"));
            assertTrue(
                scalarDecimal(url, "SELECT SUM(AMOUNT) FROM S8_LEGACY")
                    .compareTo(new java.math.BigDecimal("5.50")) == 0);

            mockMvc.perform(post("/api/insert")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(legacyBody("s8-legacy-no-key-" + suffix(),
                        Map.of("CODE", "NOKEY", "NAME", "no-key"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("缺少 API Key"))
                .andExpect(jsonPath("$.traceId").doesNotExist());
            mockMvc.perform(post("/api/insert")
                    .header("X-API-Key", rawKey)
                    .contentType(MediaType.TEXT_PLAIN)
                    .content(legacyBody("s8-legacy-415-" + suffix(),
                        Map.of("CODE", "MEDIA", "NAME", "wrong-media"))))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(415));

            String duplicateReq = "s8-legacy-duplicate-" + suffix();
            ResultActions duplicate = dispatch(startLegacy(rawKey, legacyBody(
                    duplicateReq,
                    List.of(
                        Map.of("CODE", "DUP", "NAME", "one"),
                        Map.of("CODE", "DUP", "NAME", "two")))));
            duplicate
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
            assertEquals(0, scalarInt(url, "SELECT COUNT(*) FROM S8_LEGACY WHERE CODE = ?", "DUP"));
            assertEquals(5, scalarInt(url, "SELECT COUNT(*) FROM S8_LEGACY"));

            mockMvc.perform(get("/api/admin/logs/page")
                    .header("Authorization", admin.bearer())
                    .param("apiKeyId", Long.toString(apiKeyId))
                    .param("requestId", objectReq)
                    .param("status", "SUCCESS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].apiKeyId").value(apiKeyId))
                .andExpect(jsonPath("$.items[0].requestId").value(objectReq))
                .andExpect(jsonPath("$.items[0].status").value("SUCCESS"))
                .andExpect(jsonPath("$.items[0].rowCount").value(1))
                .andExpect(jsonPath("$.items[0].affectedRows").value(1));

            MvcResult failedLogResult = mockMvc.perform(get("/api/admin/logs/page")
                    .header("Authorization", admin.bearer())
                    .param("apiKeyId", Long.toString(apiKeyId))
                    .param("requestId", duplicateReq)
                    .param("status", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].apiKeyId").value(apiKeyId))
                .andExpect(jsonPath("$.items[0].requestId").value(duplicateReq))
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].rowCount").value(2))
                .andExpect(jsonPath("$.items[0].affectedRows").value(0))
                .andReturn();
            JsonNode failedItem = objectMapper
                .readTree(failedLogResult.getResponse().getContentAsString())
                .get("items")
                .get(0);
            assertNotNull(failedItem.get("errorMessage"));
            assertFalse(failedItem.get("errorMessage").isNull());
            assertFalse(failedItem.get("errorMessage").asText().isBlank());

            mockMvc.perform(get("/api/admin/logs")
                    .header("Authorization", admin.bearer())
                    .param("limit", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
        } finally {
            dropSchema(schema);
        }
    }

    private AuthTestSupport.Session admin() throws Exception {
        return AuthTestSupport.login(mockMvc, objectMapper, "admin", ADMIN_PASSWORD);
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static String cookieHeader(AuthTestSupport.Session session, String prefix) {
        return session.setCookieHeaders().stream()
            .filter(header -> header.startsWith(prefix))
            .findFirst()
            .orElse(null);
    }

    private long mysqlDriverId(AuthTestSupport.Session admin) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/admin/jdbc-drivers")
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andReturn();
        for (JsonNode driver : objectMapper
            .readTree(result.getResponse().getContentAsString())) {
            if ("mysql".equals(driver.get("code").asText())) {
                return driver.get("id").asLong();
            }
        }
        throw new IllegalStateException("builtin mysql JDBC driver is not registered");
    }

    private long createDataSource(
        AuthTestSupport.Session admin,
        long driverId,
        String name,
        String jdbcUrl,
        String writePolicy
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("driverId", driverId);
        body.put("jdbcUrl", jdbcUrl);
        body.put("username", requiredEnv("MYSQL_USER"));
        body.put("password", requiredEnv("MYSQL_PASSWORD"));
        body.put("writePolicy", writePolicy);
        body.put("poolMax", 5);
        body.put("poolMin", 0);
        body.put("maxConcurrency", 5);
        body.put("connectionTimeoutMs", 5000);
        body.put("timezone", "UTC");
        body.put("enabled", true);
        MvcResult created = mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(body)))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper
            .readTree(created.getResponse().getContentAsString())
            .get("id")
            .asLong();
    }

    private JsonNode createToken(
        AuthTestSupport.Session admin,
        String name,
        long dataSourceId,
        List<Map<String, Object>> allowedTables,
        List<String> allowedOperations
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("dataSourceId", dataSourceId);
        body.put("inputPluginCode", "json");
        body.put("allowedTables", allowedTables);
        body.put("allowedOperations", allowedOperations);
        body.put("enabled", true);
        MvcResult created = mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(body)))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(created.getResponse().getContentAsString());
    }

    private JsonNode createApiKey(
        AuthTestSupport.Session admin,
        String name,
        long dataSourceId,
        List<String> allowedTables
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("dataSourceId", dataSourceId);
        body.put("allowedTables", allowedTables);
        MvcResult created = mockMvc.perform(post("/api/admin/api-keys")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(body)))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(created.getResponse().getContentAsString());
    }

    private static Map<String, Object> tableIdentity(
        String catalog,
        String schema,
        String table
    ) {
        Map<String, Object> value = new LinkedHashMap<>();
        if (catalog != null) {
            value.put("catalog", catalog);
        }
        if (schema != null) {
            value.put("schema", schema);
        }
        value.put("table", table);
        return value;
    }

    private static Map<String, Object> whereEq(String column, Object value) {
        return Map.of("column", column, "op", "eq", "value", value);
    }

    private static Map<String, Object> whereIn(String column, List<?> values) {
        return Map.of("column", column, "op", "in", "values", values);
    }

    private String selectRequest(
        String requestId,
        String table,
        String catalog,
        List<String> columns,
        List<Map<String, Object>> where,
        Integer limit
    ) throws Exception {
        Map<String, Object> body = baseDataRequest(requestId, "SELECT", table, catalog);
        body.put("columns", columns);
        if (where != null) {
            body.put("where", where);
        }
        if (limit != null) {
            body.put("limit", limit);
        }
        return json(body);
    }

    private String insertRequest(
        String requestId,
        String table,
        List<Map<String, Object>> rows
    ) throws Exception {
        return insertRequest(requestId, table, null, rows);
    }

    private String insertRequest(
        String requestId,
        String table,
        String catalog,
        List<Map<String, Object>> rows
    ) throws Exception {
        Map<String, Object> body = baseDataRequest(requestId, "INSERT", table, catalog);
        body.put("rows", rows);
        return json(body);
    }

    private String updateRequest(
        String requestId,
        String table,
        Map<String, Object> values,
        List<Map<String, Object>> where
    ) throws Exception {
        Map<String, Object> body = baseDataRequest(requestId, "UPDATE", table, null);
        body.put("values", values);
        if (where != null) {
            body.put("where", where);
        }
        return json(body);
    }

    private String deleteRequest(
        String requestId,
        String table,
        List<Map<String, Object>> where
    ) throws Exception {
        Map<String, Object> body = baseDataRequest(requestId, "DELETE", table, null);
        if (where != null) {
            body.put("where", where);
        }
        return json(body);
    }

    private static Map<String, Object> baseDataRequest(
        String requestId,
        String operation,
        String table,
        String catalog
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestId", requestId);
        body.put("operation", operation);
        if (catalog != null) {
            body.put("catalog", catalog);
        }
        body.put("table", table);
        return body;
    }

    private String legacyBody(String requestId, Object insertData) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestId", requestId);
        body.put("table", "S8_LEGACY");
        body.put("insert_data", insertData);
        return json(body);
    }

    private MvcResult startAsync(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    private ResultActions dispatch(MvcResult initial) throws Exception {
        return mockMvc.perform(asyncDispatch(initial));
    }

    private ResultActions postDataDirect(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/data")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
    }

    private MvcResult startLegacy(String rawKey, String body) throws Exception {
        return mockMvc.perform(post("/api/insert")
                .header("X-API-Key", rawKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    private JsonNode settings(AuthTestSupport.Session admin) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/admin/settings")
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String settingValue(AuthTestSupport.Session admin, String key) throws Exception {
        JsonNode row = findSetting(settings(admin), key);
        assertNotNull(row, "missing setting " + key);
        return row.get("value").asText();
    }

    private void updateSetting(AuthTestSupport.Session admin, String key, String value)
        throws Exception {
        JsonNode snapshot = settings(admin);
        JsonNode row = findSetting(snapshot, key);
        assertNotNull(row, "missing setting " + key);
        if (value.equals(row.get("value").asText())) {
            return;
        }
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("key", key);
        change.put("value", value);
        change.put("version", row.get("version").asLong());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("version", snapshot.get("version").asLong());
        body.put("changes", List.of(change));
        mockMvc.perform(put("/api/admin/settings")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(body)))
            .andExpect(status().isOk());
    }

    private static JsonNode findSetting(JsonNode snapshot, String key) {
        for (JsonNode row : snapshot.get("items")) {
            if (key.equals(row.get("key").asText())) {
                return row;
            }
        }
        return null;
    }

    private static boolean hasTable(JsonNode tables, String name) {
        for (JsonNode table : tables) {
            if (name.equalsIgnoreCase(table.get("table").asText())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasColumn(JsonNode columns, String name) {
        for (JsonNode column : columns) {
            if (name.equalsIgnoreCase(column.get("columnName").asText())) {
                return true;
            }
        }
        return false;
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("missing environment variable " + name);
        }
        return value;
    }

    private static String adminJdbcUrl() {
        return "jdbc:mysql://" + requiredEnv("MYSQL_HOST") + ":" + requiredEnv("MYSQL_PORT")
            + "/?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
    }

    private static String schemaJdbcUrl(String schema) {
        return "jdbc:mysql://" + requiredEnv("MYSQL_HOST") + ":" + requiredEnv("MYSQL_PORT")
            + "/" + schema
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
    }

    private static String createSchema() throws Exception {
        String schema = "gw_s8_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        try (Connection connection = DriverManager.getConnection(
                adminJdbcUrl(), requiredEnv("MYSQL_USER"), requiredEnv("MYSQL_PASSWORD"));
             Statement statement = connection.createStatement()) {
            statement.execute(
                "CREATE DATABASE `" + schema
                    + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        }
        return schema;
    }

    private static void dropSchema(String schema) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                adminJdbcUrl(), requiredEnv("MYSQL_USER"), requiredEnv("MYSQL_PASSWORD"));
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + schema + "`");
        }
    }

    private static void execute(String url, String... sqls) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                url, requiredEnv("MYSQL_USER"), requiredEnv("MYSQL_PASSWORD"));
             Statement statement = connection.createStatement()) {
            for (String sql : sqls) {
                statement.execute(sql);
            }
        }
    }

    private static int scalarInt(String url, String sql, Object... parameters) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                url, requiredEnv("MYSQL_USER"), requiredEnv("MYSQL_PASSWORD"));
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getInt(1);
            }
        }
    }

    private static String scalarString(String url, String sql, Object... parameters)
        throws Exception {
        try (Connection connection = DriverManager.getConnection(
                url, requiredEnv("MYSQL_USER"), requiredEnv("MYSQL_PASSWORD"));
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getString(1);
            }
        }
    }

    private static java.math.BigDecimal scalarDecimal(
        String url,
        String sql,
        Object... parameters
    ) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                url, requiredEnv("MYSQL_USER"), requiredEnv("MYSQL_PASSWORD"));
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getBigDecimal(1);
            }
        }
    }
}
