package com.harrystation.ingest.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class AuthTestSupport {

    private AuthTestSupport() {
    }

    public record Session(
        String accessToken,
        String csrfToken,
        String refreshToken,
        String csrfCookie,
        List<String> setCookieHeaders,
        JsonNode user
    ) {
        public String bearer() {
            return "Bearer " + accessToken;
        }

        public Cookie[] cookies() {
            return new Cookie[] {
                new Cookie("refresh_token", refreshToken),
                new Cookie("csrf_token", csrfCookie)
            };
        }
    }

    public static Session login(
        MockMvc mockMvc,
        ObjectMapper objectMapper,
        String username,
        String password
    ) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "username", username,
                    "password", password))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        List<String> setCookies = new ArrayList<>(result.getResponse().getHeaders("Set-Cookie"));
        return new Session(
            body.get("accessToken").asText(),
            body.get("csrfToken").asText(),
            cookieValue(setCookies, "refresh_token"),
            cookieValue(setCookies, "csrf_token"),
            setCookies,
            body.get("user"));
    }

    public static String cookieValue(List<String> setCookieHeaders, String name) {
        for (String header : setCookieHeaders) {
            String first = header.split(";", 2)[0];
            int separator = first.indexOf('=');
            if (separator > 0 && name.equals(first.substring(0, separator))) {
                return first.substring(separator + 1);
            }
        }
        return null;
    }
}
