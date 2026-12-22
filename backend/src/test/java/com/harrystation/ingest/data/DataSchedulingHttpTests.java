package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.config.SystemConfigService;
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
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(DataSchedulingHttpTests.SmallSchedulerConfiguration.class)
class DataSchedulingHttpTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private ApiTokenService tokenService;

    @MockitoSpyBean
    private DataExecutionPool executionPool;

    @Test
    void queueCapacityRejectsThirdRequestWith429AndRetryAfter() throws Exception {
        Target target = newTarget();
        CreatedToken token = createToken(createDataSource(target, 1));
        List<Runnable> workers = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            workers.add(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));

        MvcResult first = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"operation":"INSERT","table":"AI_SCORE",
                     "rows":[{"CODE":"first","USER_ID":1}]}
                    """))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertEquals(1, workers.size());
        MvcResult second = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"operation":"INSERT","table":"AI_SCORE",
                     "rows":[{"CODE":"second","USER_ID":2}]}
                    """))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertEquals(1, executionPool.queuedTaskCount());

        mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"operation":"INSERT","table":"AI_SCORE",
                     "rows":[{"CODE":"third","USER_ID":3}]}
                    """))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().string("Retry-After", "1"))
            .andExpect(jsonPath("$.code").value("DATA_QUEUE_FULL"));

        workers.get(0).run();
        mockMvc.perform(asyncDispatch(first)).andExpect(status().isOk());
        assertEquals(2, workers.size());
        workers.get(1).run();
        mockMvc.perform(asyncDispatch(second)).andExpect(status().isOk());
        assertEquals(2, rowCount(target));
    }

    private long createDataSource(Target target, int maxConcurrency) {
        var h2 = driverRepository.findByCode("h2").orElseThrow();
        return dataSourceRepository.insert(new DataSourceRecord(
            null,
            "http-scheduler-ds-" + UUID.randomUUID(),
            "h2",
            h2.id(),
            target.url(),
            "sa",
            "",
            WritePolicy.REQUIRE_TRANSACTION,
            5,
            0,
            maxConcurrency,
            3000,
            null,
            true,
            0,
            null,
            null));
    }

    private CreatedToken createToken(long dataSourceId) {
        String name = "http-scheduler-" + UUID.randomUUID();
        ApiTokenSecretResponse created = tokenService.create(new ApiTokenRequest(
            name,
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT),
            true,
            null));
        return new CreatedToken(created.token());
    }

    private static Target newTarget() throws Exception {
        String name = "http_scheduler_" + UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:h2:mem:" + name + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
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
        return new Target(url);
    }

    private static int rowCount(Target target) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM AI_SCORE")) {
            result.next();
            return result.getInt(1);
        }
    }

    @TestConfiguration
    static class SmallSchedulerConfiguration {

        @Bean
        @Primary
        DataSchedulingSettings smallSchedulingSettings(SystemConfigService configService) {
            return new DataSchedulingSettings(
                configService,
                1,
                1024L * 1024L,
                1024L * 1024L,
                50_000L,
                30_000L);
        }
    }

    private record Target(String url) {
    }

    private record CreatedToken(String raw) {
    }
}
