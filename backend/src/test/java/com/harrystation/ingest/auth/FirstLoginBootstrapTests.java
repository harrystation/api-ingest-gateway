package com.harrystation.ingest.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:step3_bootstrap_test;MODE=MySQL;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class FirstLoginBootstrapTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void freshDatabaseAdminMustChangePasswordBeforeAdminApis() throws Exception {
        AuthTestSupport.Session first = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");
        assertTrue(first.user().get("mustChangePassword").asBoolean());
        mockMvc.perform(get("/api/auth/me").header("Authorization", first.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value("admin"));
        mockMvc.perform(get("/api/admin/datasources").header("Authorization", first.bearer()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        mockMvc.perform(post("/api/auth/change-password")
                .header("Authorization", first.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "oldPassword", "admin",
                    "newPassword", "AdminPassword123!"))))
            .andExpect(status().isOk());
        mockMvc.perform(get("/api/auth/me").header("Authorization", first.bearer()))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "username", "admin",
                    "password", "admin"))))
            .andExpect(status().isUnauthorized());

        AuthTestSupport.Session changed = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "AdminPassword123!");
        assertFalse(changed.user().get("mustChangePassword").asBoolean());
        mockMvc.perform(get("/api/admin/datasources").header("Authorization", changed.bearer()))
            .andExpect(status().isOk());
    }
}
