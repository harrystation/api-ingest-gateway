package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.auth.UserRepository;
import com.harrystation.ingest.common.CryptoService;
import com.harrystation.ingest.data.DataCallLogEntry;
import com.harrystation.ingest.data.DataCallLogRepository;
import com.harrystation.ingest.data.DataProcessingService;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.token.ApiTokenRepository;
import com.harrystation.ingest.token.ApiTokenRequest;
import com.harrystation.ingest.token.ApiTokenSecretResponse;
import com.harrystation.ingest.token.ApiTokenService;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Deterministic fault probes that run through the real MVC/data pipeline.
 * Database-outage scenarios that require stopping a shared service are
 * intentionally not simulated here; the acceptance matrix documents their
 * verification layer.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Step8FaultInjectionTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private ApiTokenService tokenService;

    @Autowired
    private CryptoService cryptoService;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private DataCallLogRepository callLogRepository;

    @MockitoSpyBean
    private UserRepository userRepository;

    @MockitoSpyBean
    private ApiTokenRepository apiTokenRepository;

    @Test
    void unreachableTargetFailsBoundedAndRecordsSafeFailure() throws Exception {
        String requestId = "fault-unreachable-" + UUID.randomUUID();
        long dataSourceId = dataSourceRepository.insert(new DataSourceRecord(
            null,
            "fault-unreachable-" + UUID.randomUUID(),
            "mysql",
            driverRepository.findByCode("mysql").orElseThrow().id(),
            "jdbc:mysql://127.0.0.1:1/nope?connectTimeout=500&socketTimeout=500"
                + "&useSSL=false&allowPublicKeyRetrieval=true",
            "nobody",
            cryptoService.encrypt("not-a-real-password"),
            WritePolicy.REQUIRE_TRANSACTION,
            1,
            0,
            1,
            1000,
            "UTC",
            true,
            0,
            null,
            null));
        String rawToken = tokenService.create(new ApiTokenRequest(
            "fault-unreachable-" + UUID.randomUUID(),
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, "ANY_TABLE")),
            List.of(DataOperation.INSERT),
            true,
            null)).token();

        long started = System.nanoTime();
        MvcResult initial = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + rawToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of(
                    "requestId", requestId,
                    "operation", "INSERT",
                    "table", "ANY_TABLE",
                    "rows", List.of(java.util.Map.of("ID", 1))))))
            .andExpect(request().asyncStarted())
            .andReturn();
        MvcResult result = mockMvc.perform(asyncDispatch(initial)).andReturn();
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;

        assertTrue(elapsedMs < 5_000, "unreachable target must fail within a bounded time, took " + elapsedMs + "ms");
        assertTrue(result.getResponse().getStatus() >= 500, "expected a bounded 5xx failure");
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertTrue(body.has("code"));
        assertTrue(body.has("message"));
        assertTrue(body.has("traceId"));

        Integer logged = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_call_log WHERE request_id = ? AND status = 'FAILED'",
            Integer.class,
            requestId);
        assertEquals(1, logged);
    }

    @Test
    void metadataRepositoryFailureFailsClosedForAdminAndDataRequests() throws Exception {
        AuthTestSupport.Session admin = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:h2:mem:step8_fault_meta_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE AI_SCORE (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(32) NOT NULL UNIQUE,
                    USER_ID BIGINT NOT NULL
                )
                """);
        }
        long dataSourceId = dataSourceRepository.insert(new DataSourceRecord(
            null,
            "fault-meta-" + UUID.randomUUID(),
            "h2",
            driverRepository.findByCode("h2").orElseThrow().id(),
            url,
            "sa",
            "",
            WritePolicy.REQUIRE_TRANSACTION,
            1,
            0,
            1,
            3000,
            "UTC",
            true,
            0,
            null,
            null));
        String rawToken = tokenService.create(new ApiTokenRequest(
            "fault-meta-" + UUID.randomUUID(),
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT),
            true,
            null)).token();

        doThrow(new RuntimeException("simulated metadata repository outage"))
            .when(userRepository).findById(anyLong());
        doThrow(new RuntimeException("simulated metadata repository outage"))
            .when(apiTokenRepository).findByTokenHash(anyString());
        try {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/api/admin/settings")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().is5xxServerError());

            // Token authentication happens before the async handoff. A metadata
            // outage must fail the request instead of authenticating/queueing it.
            mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + rawToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"must-not-write","USER_ID":1}]}
                        """))
                .andExpect(status().is5xxServerError());
            try (Connection connection = DriverManager.getConnection(url, "sa", "");
                 Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM AI_SCORE")) {
                rows.next();
                assertEquals(0, rows.getInt(1), "denied request must not write target rows");
            }
        } finally {
            reset(userRepository);
            reset(apiTokenRepository);
        }
    }

    @Test
    void callLogInsertFailureDoesNotRewriteTheCommittedResult() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:h2:mem:step8_fault_log_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE AI_SCORE (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(32) NOT NULL UNIQUE,
                    USER_ID BIGINT NOT NULL
                )
                """);
        }
        long dataSourceId = dataSourceRepository.insert(new DataSourceRecord(
            null,
            "fault-log-" + UUID.randomUUID(),
            "h2",
            driverRepository.findByCode("h2").orElseThrow().id(),
            url,
            "sa",
            "",
            WritePolicy.REQUIRE_TRANSACTION,
            1,
            0,
            1,
            3000,
            "UTC",
            true,
            0,
            null,
            null));
        String rawToken = tokenService.create(new ApiTokenRequest(
            "fault-log-" + UUID.randomUUID(),
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT),
            true,
            null)).token();

        Logger logger = (Logger) LoggerFactory.getLogger(DataProcessingService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        doThrow(new RuntimeException("simulated call-log outage"))
            .when(callLogRepository).insert(any(DataCallLogEntry.class));
        try {
            MvcResult initial = mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + rawToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"committed","USER_ID":1}]}
                        """))
                .andExpect(request().asyncStarted())
                .andReturn();
            MvcResult result = mockMvc.perform(asyncDispatch(initial))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
            String traceId = body.get("traceId").asText();
            assertEquals("INSERT", body.get("data").get("operation").asText());

            try (Connection connection = DriverManager.getConnection(url, "sa", "");
                 Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM AI_SCORE")) {
                rows.next();
                assertEquals(1, rows.getInt(1), "the committed row must remain");
            }
            assertTrue(appender.list.stream().anyMatch(event ->
                    event.getFormattedMessage().contains("Failed to write data call log")
                        && event.getFormattedMessage().contains(traceId)),
                "the call-log outage must produce a searchable server warning");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            reset(callLogRepository);
        }
    }
}
