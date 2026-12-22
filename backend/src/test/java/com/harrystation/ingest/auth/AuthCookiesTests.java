package com.harrystation.ingest.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class AuthCookiesTests {

    @Test
    void productionCookieAttributesAreSafe() {
        AuthCookies cookies = new AuthCookies(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        cookies.setRefreshCookie(response, "refresh-value", Duration.ofMinutes(5));
        cookies.setCsrfCookie(response, "csrf-value", Duration.ofMinutes(5));

        String refresh = response.getHeaders("Set-Cookie").stream()
            .filter(value -> value.startsWith("refresh_token="))
            .findFirst()
            .orElseThrow();
        String csrf = response.getHeaders("Set-Cookie").stream()
            .filter(value -> value.startsWith("csrf_token="))
            .findFirst()
            .orElseThrow();

        assertTrue(refresh.contains("Secure"));
        assertTrue(refresh.contains("HttpOnly"));
        assertTrue(refresh.contains("SameSite=Strict"));
        assertTrue(refresh.contains("Path=/api/auth"));
        assertTrue(csrf.contains("Secure"));
        assertFalse(csrf.contains("HttpOnly"));
        assertTrue(csrf.contains("SameSite=Strict"));
        assertTrue(csrf.contains("Path=/"));
    }
}
