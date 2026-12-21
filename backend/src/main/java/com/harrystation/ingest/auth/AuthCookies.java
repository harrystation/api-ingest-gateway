package com.harrystation.ingest.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
public class AuthCookies {

    public static final String REFRESH_COOKIE = "refresh_token";
    public static final String CSRF_COOKIE = "csrf_token";
    public static final String CSRF_HEADER = "X-CSRF-Token";

    private static final String REFRESH_PATH = "/api/auth";
    private static final String CSRF_PATH = "/";

    private final boolean secure;

    public AuthCookies(@Value("${app.security.cookie-secure:false}") boolean secure) {
        this.secure = secure;
    }

    public void setRefreshCookie(HttpServletResponse response, String token, Duration maxAge) {
        add(response, ResponseCookie.from(REFRESH_COOKIE, token)
            .httpOnly(true)
            .secure(secure)
            .sameSite("Strict")
            .path(REFRESH_PATH)
            .maxAge(maxAge)
            .build());
    }

    public void setCsrfCookie(HttpServletResponse response, String token, Duration maxAge) {
        add(response, ResponseCookie.from(CSRF_COOKIE, token)
            .httpOnly(false)
            .secure(secure)
            .sameSite("Strict")
            .path(CSRF_PATH)
            .maxAge(maxAge)
            .build());
    }

    public void clear(HttpServletResponse response) {
        add(response, ResponseCookie.from(REFRESH_COOKIE, "")
            .httpOnly(true)
            .secure(secure)
            .sameSite("Strict")
            .path(REFRESH_PATH)
            .maxAge(Duration.ZERO)
            .build());
        add(response, ResponseCookie.from(CSRF_COOKIE, "")
            .httpOnly(false)
            .secure(secure)
            .sameSite("Strict")
            .path(CSRF_PATH)
            .maxAge(Duration.ZERO)
            .build());
    }

    public String readRefreshToken(HttpServletRequest request) {
        return readCookie(request, REFRESH_COOKIE);
    }

    public String readCsrfToken(HttpServletRequest request) {
        return readCookie(request, CSRF_COOKIE);
    }

    private static String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static void add(HttpServletResponse response, ResponseCookie cookie) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
