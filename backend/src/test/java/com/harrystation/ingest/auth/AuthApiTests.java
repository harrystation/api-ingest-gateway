package com.harrystation.ingest.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.config.SystemConfigService;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class AuthApiTests {

    private static final String PASSWORD = "Password123!";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SystemConfigService configService;

    @BeforeEach
    void adminCanUseAdminApi() {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
    }

    @Test
    void passwordChangeInvalidatesAccessAndRefreshAndOldPassword() throws Exception {
        UserRecord user = createUser("chg-" + suffix(), PASSWORD, "USER", false);
        AuthTestSupport.Session session = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), PASSWORD);

        mockMvc.perform(get("/api/auth/me").header("Authorization", session.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value(user.username()));

        mockMvc.perform(post("/api/auth/change-password")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of(
                    "oldPassword", PASSWORD,
                    "newPassword", "NewPassword123!"))))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/me").header("Authorization", session.bearer()))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(session.cookies())
                .header("X-CSRF-Token", session.csrfToken()))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("username", user.username(), "password", PASSWORD))))
            .andExpect(status().isUnauthorized());
        AuthTestSupport.Session relogin = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), "NewPassword123!");
        assertEquals(user.username(), relogin.user().get("username").asText());
    }

    @Test
    void adminResetAndDisableRevokeExistingSession() throws Exception {
        UserRecord user = createUser("adm-" + suffix(), PASSWORD, "USER", false);
        AuthTestSupport.Session userSession = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), PASSWORD);
        AuthTestSupport.Session admin = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");

        mockMvc.perform(post("/api/admin/users/{id}/reset-password", user.id())
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("newPassword", "ResetPassword123!"))))
            .andExpect(status().isOk());
        mockMvc.perform(get("/api/auth/me").header("Authorization", userSession.bearer()))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(userSession.cookies())
                .header("X-CSRF-Token", userSession.csrfToken()))
            .andExpect(status().isUnauthorized());

        AuthTestSupport.Session afterReset = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), "ResetPassword123!");
        mockMvc.perform(put("/api/admin/users/{id}", user.id())
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("enabled", false))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(get("/api/auth/me").header("Authorization", afterReset.bearer()))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(afterReset.cookies())
                .header("X-CSRF-Token", afterReset.csrfToken()))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("username", user.username(), "password", "ResetPassword123!"))))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
    }

    @Test
    void userRoleCannotAccessAdminApis() throws Exception {
        UserRecord user = createUser("usr-" + suffix(), PASSWORD, "USER", false);
        AuthTestSupport.Session session = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), PASSWORD);
        mockMvc.perform(get("/api/auth/me").header("Authorization", session.bearer()))
            .andExpect(status().isOk());
        mockMvc.perform(get("/api/admin/datasources").header("Authorization", session.bearer()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/admin/tokens").header("Authorization", session.bearer()))
            .andExpect(status().isForbidden());
    }

    @Test
    void mustChangePasswordAllowsOnlyAccountEndpointsAndRefresh() throws Exception {
        UserRecord user = createUser("mcp-" + suffix(), PASSWORD, "ADMIN", true);
        AuthTestSupport.Session session = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), PASSWORD);
        assertTrue(session.user().get("mustChangePassword").asBoolean());

        mockMvc.perform(get("/api/auth/me").header("Authorization", session.bearer()))
            .andExpect(status().isOk());
        mockMvc.perform(get("/api/admin/datasources").header("Authorization", session.bearer()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        mockMvc.perform(get("/api/admin/tokens").header("Authorization", session.bearer()))
            .andExpect(status().isForbidden());

        MvcResult refreshed = mockMvc.perform(post("/api/auth/refresh")
                .cookie(session.cookies())
                .header("X-CSRF-Token", session.csrfToken()))
            .andExpect(status().isOk())
            .andReturn();
        String refreshedAccess = objectMapper.readTree(refreshed.getResponse().getContentAsString())
            .get("accessToken").asText();
        mockMvc.perform(post("/api/auth/change-password")
                .header("Authorization", "Bearer " + refreshedAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of(
                    "oldPassword", PASSWORD,
                    "newPassword", "ChangedPassword123!"))))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + refreshedAccess))
            .andExpect(status().isUnauthorized());
        AuthTestSupport.Session relogin = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), "ChangedPassword123!");
        assertFalse(relogin.user().get("mustChangePassword").asBoolean());
        mockMvc.perform(get("/api/admin/datasources").header("Authorization", relogin.bearer()))
            .andExpect(status().isOk());
    }

    @Test
    void refreshEnforcesCsrfOriginAndCookieAttributes() throws Exception {
        UserRecord user = createUser("csrf-" + suffix(), PASSWORD, "USER", false);
        AuthTestSupport.Session session = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), PASSWORD);

        String refreshCookie = header(session, "refresh_token=");
        String csrfCookie = header(session, "csrf_token=");
        assertNotNull(refreshCookie);
        assertNotNull(csrfCookie);
        assertTrue(refreshCookie.contains("HttpOnly"));
        assertTrue(refreshCookie.contains("SameSite=Strict"));
        assertTrue(refreshCookie.contains("Path=/api/auth"));
        assertFalse(refreshCookie.contains("Secure"));
        assertFalse(csrfCookie.contains("HttpOnly"));
        assertTrue(csrfCookie.contains("SameSite=Strict"));
        assertTrue(csrfCookie.contains("Path=/"));

        mockMvc.perform(post("/api/auth/login")
                .header("Origin", "http://evil.example")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("username", user.username(), "password", PASSWORD))))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORIGIN_FORBIDDEN"));

        mockMvc.perform(post("/api/auth/refresh").cookie(session.cookies()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(session.cookies())
                .header("X-CSRF-Token", "wrong"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(session.cookies())
                .header("X-CSRF-Token", session.csrfToken())
                .header("Origin", "http://evil.example"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORIGIN_FORBIDDEN"));
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(session.cookies())
                .header("X-CSRF-Token", session.csrfToken())
                .header("Origin", "http://127.0.0.1:3316"))
            .andExpect(status().isOk());
    }

    @Test
    void logoutRevokesFamilyAndClearsCookies() throws Exception {
        UserRecord user = createUser("out-" + suffix(), PASSWORD, "USER", false);
        AuthTestSupport.Session session = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), PASSWORD);
        MvcResult logout = mockMvc.perform(post("/api/auth/logout")
                .cookie(session.cookies())
                .header("X-CSRF-Token", session.csrfToken()))
            .andExpect(status().isOk())
            .andReturn();
        String clearedRefresh = logout.getResponse().getHeaders("Set-Cookie").stream()
            .filter(header -> header.startsWith("refresh_token="))
            .findFirst()
            .orElseThrow();
        assertTrue(clearedRefresh.contains("Max-Age=0"));
        mockMvc.perform(post("/api/auth/refresh")
                .cookie(session.cookies())
                .header("X-CSRF-Token", session.csrfToken()))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void registrationSwitchRoleInjectionAndExistingLogin() throws Exception {
        String username = "reg-" + suffix();
        try {
            setRegistration(false);
            mockMvc.perform(get("/api/auth/public-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registrationEnabled").value(false));
            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REGISTRATION_DISABLED"));

            setRegistration(true);
            mockMvc.perform(get("/api/auth/public-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registrationEnabled").value(true));
            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of(
                        "username", "inject-" + suffix(),
                        "password", PASSWORD,
                        "role", "ADMIN"))))
                .andExpect(status().isBadRequest());
            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of("username", username, "password", "short"))))
                .andExpect(status().isBadRequest());
            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.mustChangePassword").value(false));
            mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isConflict());

            AuthTestSupport.Session registered = AuthTestSupport.login(
                mockMvc, objectMapper, username, PASSWORD);
            mockMvc.perform(get("/api/admin/tokens").header("Authorization", registered.bearer()))
                .andExpect(status().isForbidden());

            setRegistration(false);
            AuthTestSupport.login(mockMvc, objectMapper, username, PASSWORD);
        } finally {
            setRegistration(false);
        }
    }

    private UserRecord createUser(String username, String password, String role, boolean mustChange) {
        long id = userRepository.insert(
            username,
            passwordEncoder.encode(password),
            role,
            true,
            mustChange);
        return userRepository.findById(id).orElseThrow();
    }

    private void setRegistration(boolean enabled) {
        configService.updateValues(Map.of("auth.registration.enabled", Boolean.toString(enabled)), "test");
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private static String header(AuthTestSupport.Session session, String prefix) {
        return session.setCookieHeaders().stream()
            .filter(header -> header.startsWith(prefix))
            .findFirst()
            .orElse(null);
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
