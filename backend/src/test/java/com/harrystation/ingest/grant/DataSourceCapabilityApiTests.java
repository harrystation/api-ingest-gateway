package com.harrystation.ingest.grant;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DataSourceCapabilityApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JdbcDriverRepository driverRepository;

    private String adminToken;

    @BeforeEach
    void prepare() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        adminToken = AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin").accessToken();
    }

    @Test
    void createDefaultsAndOmissionSemanticsAreFrozen() throws Exception {
        String name = "cap-default-" + suffix();
        MvcResult created = mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dataSourceBody(name, null, false))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(4))
            .andExpect(jsonPath("$.allowTableInfo").value(false))
            .andReturn();
        JsonNode body = objectMapper.readTree(created.getResponse().getContentAsString());
        long id = Long.parseLong(body.get("id").asText());
        long version = body.get("version").asLong();

        Map<String, Object> update = dataSourceBody(name + "-renamed", version, false);
        update.put("version", version);
        mockMvc.perform(put("/api/admin/datasources/" + id)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(update)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(4))
            .andExpect(jsonPath("$.allowTableInfo").value(false))
            .andExpect(jsonPath("$.version").value(version + 1));
    }

    @Test
    void explicitEmptyAndFalseSemanticsAreDistinctFromOmission() throws Exception {
        String emptyCrud = "cap-tableinfo-" + suffix();
        MvcResult tableInfoOnly = mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dataSourceWithCapabilities(
                    emptyCrud, List.of(), true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(0))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andReturn();
        JsonNode tableInfoBody = objectMapper.readTree(tableInfoOnly.getResponse().getContentAsString());
        long tableInfoId = Long.parseLong(tableInfoBody.get("id").asText());

        Map<String, Object> preserve = dataSourceBody(emptyCrud + "-renamed", 0L, false);
        preserve.put("version", 0);
        mockMvc.perform(put("/api/admin/datasources/" + tableInfoId)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(preserve)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(0))
            .andExpect(jsonPath("$.allowTableInfo").value(true));

        mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dataSourceWithCapabilities(
                    "cap-none-" + suffix(), List.of(), false))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dataSourceWithCapabilities(
                    "cap-both-empty-" + suffix(), List.of(), null))))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dataSourceWithCapabilities(
                    "cap-duplicate-" + suffix(), List.of("SELECT", "SELECT"), true))))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dataSourceWithCapabilities(
                    "cap-unknown-" + suffix(), List.of("TABLE_INFO"), true))))
            .andExpect(status().isBadRequest());
    }

    @Test
    void updateCanShrinkButCannotRemoveBothCapabilities() throws Exception {
        String name = "cap-shrink-" + suffix();
        MvcResult created = mockMvc.perform(post("/api/admin/datasources")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dataSourceWithCapabilities(
                    name, List.of("SELECT", "INSERT"), true))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode body = objectMapper.readTree(created.getResponse().getContentAsString());
        long id = Long.parseLong(body.get("id").asText());

        mockMvc.perform(put("/api/admin/datasources/" + id)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", name,
                    "version", 0,
                    "allowedOperations", List.of(),
                    "allowTableInfo", false))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(put("/api/admin/datasources/" + id)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", name,
                    "version", 0,
                    "allowedOperations", List.of("SELECT"),
                    "allowTableInfo", false))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(1))
            .andExpect(jsonPath("$.allowTableInfo").value(false))
            .andExpect(jsonPath("$.version").value(1));
    }

    private Map<String, Object> dataSourceBody(String name, Long version, boolean includeCapabilities) {
        Map<String, Object> body = baseDataSource(name);
        if (version != null) {
            body.put("version", version);
            body.remove("password");
        }
        if (includeCapabilities) {
            body.put("allowedOperations", List.of("INSERT", "SELECT", "DELETE"));
            body.put("allowTableInfo", true);
        }
        return body;
    }

    private Map<String, Object> dataSourceWithCapabilities(
        String name,
        List<String> allowedOperations,
        Boolean allowTableInfo
    ) {
        Map<String, Object> body = baseDataSource(name);
        body.put("allowedOperations", allowedOperations);
        if (allowTableInfo != null) {
            body.put("allowTableInfo", allowTableInfo);
        }
        return body;
    }

    private Map<String, Object> baseDataSource(String name) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("driverId", driverRepository.findByCode("h2").orElseThrow().id());
        body.put("jdbcUrl", "jdbc:h2:mem:cap-" + suffix() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        body.put("username", "sa");
        body.put("password", "");
        return body;
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }
}
