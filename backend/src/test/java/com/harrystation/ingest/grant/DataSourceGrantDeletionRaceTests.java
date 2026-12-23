package com.harrystation.ingest.grant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserService;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.datasource.DataSourceService;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DataSourceGrantDeletionRaceTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private DataSourceService dataSourceService;

    @Autowired
    private DataSourceGrantRepository grantRepository;

    @Autowired
    private UserService userService;

    @MockitoSpyBean
    private DataSourceRepository dataSourceRepository;

    private String adminToken;

    @BeforeEach
    void prepare() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        adminToken = AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin").accessToken();
        reset(dataSourceRepository);
    }

    @Test
    void grantInsertedAfterReferenceCheckMapsDeleteToDocumentedConflict() throws Exception {
        String suffix = suffix();
        DataSourceResponse dataSource = dataSourceService.create(new DataSourceRequest(
            "delete-race-ds-" + suffix,
            driverRepository.findByCode("h2").orElseThrow().id(),
            "jdbc:h2:mem:delete_race_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            "",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            true,
            List.of(DataOperation.SELECT),
            false));
        long dataSourceId = Long.parseLong(dataSource.id());
        UserRecord user = userService.create(
            "delete-race-user-" + suffix, "Password123!", "USER", true);

        doAnswer(invocation -> {
            long grantId = grantRepository.insert(new DataSourceGrantRecord(
                -1L,
                user.id(),
                dataSourceId,
                "[{\"catalog\":null,\"schema\":null,\"table\":\"T\"}]",
                "[\"SELECT\"]",
                false,
                0L,
                null,
                null,
                null));
            grantRepository.insertCurrent(user.id(), dataSourceId, grantId);
            return invocation.callRealMethod();
        }).when(dataSourceRepository).deleteById(dataSourceId);

        mockMvc.perform(delete("/api/admin/datasources/" + dataSourceId)
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("DATASOURCE_IN_USE"))
            .andExpect(jsonPath("$.details.dataSourceGrants").value(1));

        assertEquals(1, jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_source WHERE id = ?", Integer.class, dataSourceId));
        assertEquals(1, jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            Integer.class, user.id(), dataSourceId));
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }
}
