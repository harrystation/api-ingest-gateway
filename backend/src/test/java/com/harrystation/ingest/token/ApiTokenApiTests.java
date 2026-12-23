package com.harrystation.ingest.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.input.InputPlugin;
import com.harrystation.ingest.input.InputPluginDescriptor;
import com.harrystation.ingest.input.InputPluginRegistry;
import java.sql.Timestamp;
import java.time.Instant;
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
class ApiTokenApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private ApiTokenAuthenticator authenticator;

    @Autowired
    private ApiTokenScopeService scopeService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private AuthTestSupport.Session admin;

    @BeforeEach
    void adminSession() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        admin = AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin");
    }

    @Test
    void tokenCrudMasksSecretsAndRevocationIsPermanent() throws Exception {
        long dataSourceId = createDataSource(true);
        Map<String, Object> request = tokenRequest(
            "token-" + suffix(),
            dataSourceId,
            List.of(table("CAT", "PUB", "AI_SCORE")),
            List.of("INSERT", "SELECT"));
        MvcResult created = mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(request)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenInfo.name").value(request.get("name")))
            .andExpect(jsonPath("$.tokenInfo.inputPluginCode").value("json"))
            .andExpect(jsonPath("$.tokenInfo.allowedTables[0].catalog").value("CAT"))
            .andExpect(jsonPath("$.tokenInfo.allowedTables[0].schema").value("PUB"))
            .andExpect(jsonPath("$.tokenInfo.allowedTables[0].table").value("AI_SCORE"))
            .andExpect(jsonPath("$.tokenInfo.tokenPrefix").isString())
            .andExpect(jsonPath("$.tokenInfo.enabled").value(true))
            .andExpect(jsonPath("$.tokenInfo.revoked").value(false))
            .andReturn();
        JsonNode createdBody = objectMapper.readTree(created.getResponse().getContentAsString());
        String rawToken = createdBody.get("token").asText();
        String tokenId = createdBody.get("tokenInfo").get("id").asText();
        String tokenPrefix = createdBody.get("tokenInfo").get("tokenPrefix").asText();
        assertTrue(rawToken.startsWith("igt_"));
        assertFalse(rawToken.equals(tokenPrefix));
        assertFalse(created.getResponse().getContentAsString().contains("tokenHash"));

        MvcResult list = mockMvc.perform(get("/api/admin/tokens")
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andReturn();
        String listBody = list.getResponse().getContentAsString();
        assertFalse(listBody.contains(rawToken));
        assertFalse(listBody.contains("tokenHash"));
        MvcResult detail = mockMvc.perform(get("/api/admin/tokens/{id}", tokenId)
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andReturn();
        assertFalse(detail.getResponse().getContentAsString().contains(rawToken));
        assertFalse(detail.getResponse().getContentAsString().contains("tokenHash"));

        AuthenticatedApiToken authenticated = authenticator.authenticate(rawToken);
        assertEquals(Long.parseLong(tokenId), authenticated.record().id());

        mockMvc.perform(put("/api/admin/tokens/{id}", tokenId)
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(withEnabled(request, false))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(false));
        ApiException disabled = assertThrows(
            ApiException.class,
            () -> authenticator.authenticate(rawToken));
        assertEquals("UNAUTHENTICATED", disabled.getCode());
        mockMvc.perform(put("/api/admin/tokens/{id}", tokenId)
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(withEnabled(request, true))))
            .andExpect(status().isOk());
        authenticator.authenticate(rawToken);

        mockMvc.perform(delete("/api/admin/tokens/{id}", tokenId)
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk());
        mockMvc.perform(put("/api/admin/tokens/{id}", tokenId)
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(withEnabled(request, true))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));
        assertThrows(ApiException.class, () -> authenticator.authenticate(rawToken));

        mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                .header("Authorization", admin.bearer()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("DATASOURCE_IN_USE"));
    }

    @Test
    void rotateAtomicallyReplacesSecretAndRevokesOldToken() throws Exception {
        long dataSourceId = createDataSource(true);
        Map<String, Object> request = tokenRequest(
            "rotate-" + suffix(),
            dataSourceId,
            List.of(table("CAT", "PUB", "T_ROTATE")),
            List.of("INSERT"));
        JsonNode created = objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(request)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        String oldToken = created.get("token").asText();
        String oldId = created.get("tokenInfo").get("id").asText();

        JsonNode rotated = objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens/{id}/rotate", oldId)
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        String newToken = rotated.get("token").asText();
        String newId = rotated.get("tokenInfo").get("id").asText();
        assertFalse(oldToken.equals(newToken));
        assertFalse(oldId.equals(newId));
        assertThrows(ApiException.class, () -> authenticator.authenticate(oldToken));
        assertEquals(Long.parseLong(newId), authenticator.authenticate(newToken).record().id());
        mockMvc.perform(get("/api/admin/tokens/{id}", oldId)
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(true));
    }

    @Test
    void scopeUsesExactStructuredIdentityAndNoWildcard() throws Exception {
        long dataSourceId = createDataSource(true);
        Map<String, Object> request = tokenRequest(
            "scope-" + suffix(),
            dataSourceId,
            List.of(
                table("CAT", "PUB", "AI_SCORE"),
                table(" ", "  ", " DEFAULT_TABLE ")),
            List.of("INSERT", "SELECT"));
        JsonNode created = objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(request)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        assertTrue(created.get("tokenInfo").get("allowedTables").get(1).get("catalog").isNull());
        assertTrue(created.get("tokenInfo").get("allowedTables").get(1).get("schema").isNull());
        String raw = created.get("token").asText();
        AuthenticatedApiToken token = authenticator.authenticate(raw);

        scopeService.requireOperation(token, DataOperation.INSERT);
        scopeService.requireOperation(token, DataOperation.SELECT);
        assertThrows(ApiException.class, () -> scopeService.requireOperation(token, DataOperation.DELETE));
        scopeService.requireTable(token, "CAT", "PUB", "AI_SCORE");
        scopeService.requireTable(token, null, null, "DEFAULT_TABLE");
        assertThrows(ApiException.class, () -> scopeService.requireTable(token, "CAT", "PUB", "AIXSCORE"));
        assertThrows(ApiException.class, () -> scopeService.requireTable(token, "CAT", "OTHER", "AI_SCORE"));
        assertThrows(ApiException.class, () -> scopeService.requireTable(token, null, null, "%"));
    }

    @Test
    void machineTokenAndAdminJwtAreNotInterchangeable() throws Exception {
        long dataSourceId = createDataSource(true);
        long otherDataSourceId = createDataSource(true);
        Map<String, Object> request = tokenRequest(
            "distinct-" + suffix(),
            dataSourceId,
            List.of(table("CAT", "PUB", "T_DISTINCT")),
            List.of("INSERT"));
        JsonNode created = objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(request)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        String raw = created.get("token").asText();

        assertThrows(ApiException.class, () -> authenticator.authenticate(admin.accessToken()));
        mockMvc.perform(get("/api/admin/tokens")
                .header("Authorization", "Bearer " + raw))
            .andExpect(status().isUnauthorized());

        AuthenticatedApiToken token = authenticator.authenticate(raw);
        assertEquals(dataSourceId, token.dataSourceId());
        assertEquals(dataSourceId, scopeService.requireDataSource(token).id());
        assertThrows(
            ApiException.class,
            () -> scopeService.requireDataSource(token, otherDataSourceId));
    }

    @Test
    void legacyStringAllowedTablesAreReadAsStructuredIdentities() throws Exception {
        long dataSourceId = createDataSource(true);
        String hash = "d".repeat(64);
        jdbcTemplate.update(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled) "
                + "VALUES ('legacy-shape', ?, 'json', ?, 'legacy-prefix', '[\"LEGACY_TABLE\"]', '[\"INSERT\"]', TRUE)",
            dataSourceId,
            hash);
        MvcResult list = mockMvc.perform(get("/api/admin/tokens")
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode rows = objectMapper.readTree(list.getResponse().getContentAsString());
        JsonNode legacy = null;
        for (JsonNode row : rows) {
            if ("legacy-shape".equals(row.get("name").asText())) {
                legacy = row;
                break;
            }
        }
        assertNotNull(legacy);
        assertEquals("LEGACY_TABLE", legacy.get("allowedTables").get(0).get("table").asText());
        assertTrue(legacy.get("allowedTables").get(0).get("catalog").isNull());
        assertTrue(legacy.get("allowedTables").get(0).get("schema").isNull());
    }

    @Test
    void validationChecksOperationsPluginAndDataSourceState() throws Exception {
        long enabledDataSourceId = createDataSource(true);
        long disabledDataSourceId = createDataSource(false);

        mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(tokenRequest(
                    "empty-ops-" + suffix(),
                    enabledDataSourceId,
                    List.of(table("CAT", "PUB", "T")),
                    List.of()))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(tokenRequest(
                    "no-tables-" + suffix(),
                    enabledDataSourceId,
                    List.of(),
                    List.of("INSERT")))))
            .andExpect(status().isBadRequest());
        Map<String, Object> unknownPlugin = new LinkedHashMap<>(tokenRequest(
            "plugin-" + suffix(),
            enabledDataSourceId,
            List.of(table("CAT", "PUB", "T")),
            List.of("INSERT")));
        unknownPlugin.put("inputPluginCode", "not-installed");
        mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(unknownPlugin)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PLUGIN_NOT_FOUND"));

        Map<String, Object> defaultPlugin = new LinkedHashMap<>(tokenRequest(
            "default-plugin-" + suffix(),
            enabledDataSourceId,
            List.of(table("CAT", "PUB", "T_DEFAULT")),
            List.of("INSERT")));
        defaultPlugin.remove("inputPluginCode");
        JsonNode defaultPluginCreated = objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(defaultPlugin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenInfo.inputPluginCode").value("json"))
            .andReturn().getResponse().getContentAsString());
        mockMvc.perform(put("/api/admin/tokens/{id}", defaultPluginCreated.get("tokenInfo").get("id").asText())
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(tokenRequest(
                    "moved-to-disabled-" + suffix(),
                    disabledDataSourceId,
                    List.of(table("CAT", "PUB", "T_DISABLED")),
                    List.of("INSERT")))))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("DATASOURCE_DISABLED"));

        mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(tokenRequest(
                    "disabled-ds-" + suffix(),
                    disabledDataSourceId,
                    List.of(table("CAT", "PUB", "T")),
                    List.of("INSERT")))))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("DATASOURCE_DISABLED"));

        mockMvc.perform(get("/api/admin/input-plugins")
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].code").value("json"));
    }

    @Test
    void pluginRegistryRejectsOperationsOutsidePluginSupport() {
        InputPlugin partial = new InputPlugin() {
            @Override
            public InputPluginDescriptor descriptor() {
                return new InputPluginDescriptor(
                    "partial", "Partial", "1", List.of("application/json"),
                    List.of(DataOperation.INSERT), "test");
            }

            @Override
            public com.harrystation.ingest.data.dto.DataRequest parse(byte[] input) {
                throw new UnsupportedOperationException();
            }
        };
        InputPluginRegistry registry = InputPluginRegistry.forTesting(partial);
        assertThrows(ApiException.class, () -> registry.requireSupportsOperations(
            "partial", List.of(DataOperation.INSERT, DataOperation.DELETE)));
        registry.requireSupportsOperations("partial", List.of(DataOperation.INSERT));
    }

    @Test
    void expiredAndDisabledTokensFailAuthentication() throws Exception {
        long dataSourceId = createDataSource(true);
        Map<String, Object> request = tokenRequest(
            "expiry-" + suffix(),
            dataSourceId,
            List.of(table("CAT", "PUB", "T_EXPIRY")),
            List.of("INSERT"));
        JsonNode created = objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(request)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        String raw = created.get("token").asText();
        String id = created.get("tokenInfo").get("id").asText();
        authenticator.authenticate(raw);

        jdbcTemplate.update(
            "UPDATE api_token SET expires_at = ? WHERE id = ?",
            Timestamp.from(Instant.now().minusSeconds(5)),
            Long.parseLong(id));
        assertThrows(ApiException.class, () -> authenticator.authenticate(raw));
        mockMvc.perform(get("/api/admin/tokens/{id}", id)
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.expired").value(true));
    }

    @Test
    void revokedTokenSoftDeletePreservesHistoryAndBatchIsAtomic() throws Exception {
        long source = createDataSource(true);
        String name = "archive-" + suffix();
        var ids = new java.util.ArrayList<Long>();
        var rawTokens = new java.util.ArrayList<String>();
        for (int i=0;i<2;i++) {
            JsonNode created = objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(json(tokenRequest(name+i, source, List.of(table("CAT","PUB","T_ARCHIVE")), List.of("INSERT")))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            ids.add(created.path("tokenInfo").path("id").asLong());
            rawTokens.add(created.path("token").asText());
        }
        mockMvc.perform(post("/api/admin/tokens/delete").contentType(MediaType.APPLICATION_JSON).content(json(Map.of("ids",ids))))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/admin/tokens/"+ids.get(0)+"/delete").header("Authorization",admin.bearer()))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TOKEN_NOT_REVOKED"));
        mockMvc.perform(delete("/api/admin/tokens/"+ids.get(0)).header("Authorization",admin.bearer())).andExpect(status().isOk());
        // First row would be archived before the second fails; the whole transaction must roll back.
        mockMvc.perform(post("/api/admin/tokens/delete").header("Authorization",admin.bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("ids",ids)))).andExpect(status().isConflict());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM api_token_archive WHERE token_id = ?", Integer.class, ids.get(0)));
        mockMvc.perform(delete("/api/admin/tokens/"+ids.get(1)).header("Authorization",admin.bearer())).andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/tokens/delete").header("Authorization",admin.bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("ids",ids)))).andExpect(status().isOk());
        for(long id:ids) {
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM api_token WHERE id = ?", Integer.class,id));
            assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM api_token_archive WHERE token_id = ?", Integer.class,id));
            mockMvc.perform(get("/api/admin/tokens/"+id).header("Authorization",admin.bearer())).andExpect(status().isNotFound());
        }
        for(String raw:rawTokens) assertThrows(ApiException.class, () -> authenticator.authenticate(raw));
        mockMvc.perform(get("/api/admin/tokens/page").param("name",name).param("status","all").header("Authorization",admin.bearer()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mockMvc.perform(post("/api/admin/tokens/delete").header("Authorization",admin.bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("ids",List.of())))).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/admin/tokens/page").param("status","wrong").header("Authorization",admin.bearer()))
            .andExpect(status().isBadRequest());
    }
    @Test
    void activeFilterExcludesDisabledAndExpiredTokens() throws Exception {
        long source = createDataSource(true);
        String name = "filter-" + suffix();
        for (int i=0; i<3; i++) {
            JsonNode created=objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization",admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(json(tokenRequest(name+i,source,List.of(table("CAT","PUB","T_FILTER")),List.of("INSERT")))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            long id=created.path("tokenInfo").path("id").asLong();
            if(i==1) jdbcTemplate.update("UPDATE api_token SET enabled=FALSE WHERE id=?",id);
            if(i==2) jdbcTemplate.update("UPDATE api_token SET expires_at=? WHERE id=?",Timestamp.from(Instant.now().minusSeconds(60)),id);
        }
        mockMvc.perform(get("/api/admin/tokens/page").param("name",name).param("status","active").header("Authorization",admin.bearer()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mockMvc.perform(get("/api/admin/tokens/page").param("name",name).param("status","all").header("Authorization",admin.bearer()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3));
    }
    @Autowired private ApiTokenService tokenService;

    @Test
    void concurrentDeleteCannotCreateDuplicateArchiveRows() throws Exception {
        JsonNode created=objectMapper.readTree(mockMvc.perform(post("/api/admin/tokens")
            .header("Authorization",admin.bearer()).contentType(MediaType.APPLICATION_JSON)
            .content(json(tokenRequest("race-"+suffix(),createDataSource(true),List.of(table("CAT","PUB","T_RACE")),List.of("INSERT")))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long id=created.path("tokenInfo").path("id").asLong();
        tokenService.revoke(id);
        var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        var gate=new java.util.concurrent.CountDownLatch(1);
        try {
            java.util.concurrent.Callable<Integer> action=()->{
                gate.await();
                try{tokenService.archive(List.of(id));return 200;}
                catch(ApiException ex){return ex.getStatus().value();}
            };
            var first=executor.submit(action);var second=executor.submit(action);gate.countDown();
            var results=List.of(first.get(15,java.util.concurrent.TimeUnit.SECONDS),second.get(15,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1,results.stream().filter(code->code==200).count());
            assertEquals(1,results.stream().filter(code->code==404 || code==409).count());
            assertEquals(1,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM api_token_archive WHERE token_id=?",Integer.class,id));
        } finally {executor.shutdownNow();}
    }
    private long createDataSource(boolean enabled) {
        var h2 = driverRepository.findByCode("h2").orElseThrow();
        return dataSourceRepository.insert(new DataSourceRecord(
            null,
            "token-ds-" + UUID.randomUUID(),
            "h2",
            h2.id(),
            "jdbc:h2:mem:token_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1",
            "sa",
            "",
            WritePolicy.REQUIRE_TRANSACTION,
            5,
            0,
            5,
            3000,
            null,
            enabled,
            0,
            null,
            null));
    }

    private Map<String, Object> tokenRequest(
        String name,
        long dataSourceId,
        List<Map<String, Object>> tables,
        List<String> operations
    ) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("name", name);
        request.put("dataSourceId", dataSourceId);
        request.put("inputPluginCode", "json");
        request.put("allowedTables", tables);
        request.put("allowedOperations", operations);
        request.put("enabled", true);
        return request;
    }

    private Map<String, Object> withEnabled(Map<String, Object> request, boolean enabled) {
        Map<String, Object> copy = new LinkedHashMap<>(request);
        copy.put("enabled", enabled);
        return copy;
    }

    private static Map<String, Object> table(String catalog, String schema, String table) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("catalog", catalog);
        value.put("schema", schema);
        value.put("table", table);
        return value;
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
