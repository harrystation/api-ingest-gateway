package com.harrystation.ingest.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TokenUtil;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record LoginRequest(
        @NotBlank(message = "用户名不能为空") String username,
        @NotBlank(message = "密码不能为空") String password
    ) {
    }

    public record ChangePasswordRequest(
        @NotBlank(message = "旧密码不能为空") String oldPassword,
        @NotBlank(message = "新密码不能为空") String newPassword
    ) {
    }

    public record AuthResponse(
        String accessToken,
        String tokenType,
        int expiresIn,
        String csrfToken,
        UserResponse user
    ) {
    }

    private final AuthService authService;
    private final AuthCookies authCookies;
    private final SystemConfigService configService;
    private final String allowedOrigins;

    public AuthController(
        AuthService authService,
        AuthCookies authCookies,
        SystemConfigService configService,
        @Value("${app.security.allowed-origins:}") String allowedOrigins
    ) {
        this.authService = authService;
        this.authCookies = authCookies;
        this.configService = configService;
        this.allowedOrigins = allowedOrigins;
    }

    @PostMapping("/login")
    public AuthResponse login(
        @Valid @RequestBody LoginRequest request,
        HttpServletRequest httpRequest,
        HttpServletResponse response
    ) {
        requireAllowedOrigin(httpRequest);
        AuthService.LoginResult result = authService.login(
            request.username(),
            request.password(),
            httpRequest.getRemoteAddr());
        String csrfToken = TokenUtil.csrfToken();
        Duration maxAge = Duration.ofSeconds(result.refreshTtlSeconds());
        authCookies.setRefreshCookie(response, result.refreshToken(), maxAge);
        authCookies.setCsrfCookie(response, csrfToken, maxAge);
        return new AuthResponse(
            result.accessToken(),
            "Bearer",
            result.accessTtlSeconds(),
            csrfToken,
            UserResponse.from(result.user()));
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        requireAllowedOrigin(request);
        validateCsrf(request);
        String refreshToken = authCookies.readRefreshToken(request);
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "登录已过期，请重新登录");
        }
        AuthService.RefreshResult result = authService.refresh(refreshToken);
        Duration maxAge = Duration.ofSeconds(result.refreshTtlSeconds());
        String csrfToken = authCookies.readCsrfToken(request);
        authCookies.setRefreshCookie(response, result.refreshToken(), maxAge);
        authCookies.setCsrfCookie(response, csrfToken, maxAge);
        return new AuthResponse(
            result.accessToken(),
            "Bearer",
            result.accessTtlSeconds(),
            csrfToken,
            UserResponse.from(result.user()));
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        requireAllowedOrigin(request);
        String refreshToken = authCookies.readRefreshToken(request);
        if (refreshToken != null && !refreshToken.isBlank()) {
            validateCsrf(request);
            authService.logout(refreshToken);
        }
        authCookies.clear(response);
        return Map.of("message", "已退出");
    }

    @PostMapping("/register")
    public UserResponse register(
        @RequestBody JsonNode body,
        HttpServletRequest httpRequest
    ) {
        requireAllowedOrigin(httpRequest);
        if (body == null || !body.isObject()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请求体格式不正确");
        }
        for (Map.Entry<String, JsonNode> field : body.properties()) {
            if (!"username".equals(field.getKey()) && !"password".equals(field.getKey())) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "注册请求只能包含 username 和 password");
            }
        }
        return UserResponse.from(authService.register(
            registerText(body, "username"),
            registerText(body, "password")));
    }

    private static String registerText(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "字段类型不正确");
        }
        return value.asText();
    }

    @GetMapping("/public-config")
    public Map<String, Object> publicConfig() {
        return Map.of(
            "registrationEnabled",
            configService.getBoolean(ConfigKeys.AUTH_REGISTRATION_ENABLED, false));
    }

    @GetMapping("/me")
    public UserResponse me(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser current
    ) {
        return UserResponse.from(authService.requireUser(current.id()));
    }

    @PostMapping("/change-password")
    public Map<String, Object> changePassword(
        @Valid @RequestBody ChangePasswordRequest request,
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser current,
        HttpServletResponse response
    ) {
        authService.changePassword(current.id(), request.oldPassword(), request.newPassword());
        authCookies.clear(response);
        return Map.of("message", "密码已修改，请重新登录");
    }

    private void requireAllowedOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return;
        }
        String normalizedOrigin = trimTrailingSlash(origin.trim());
        if (allowedOrigins == null) {
            return;
        }
        for (String allowed : allowedOrigins.split(",")) {
            if (normalizedOrigin.equalsIgnoreCase(trimTrailingSlash(allowed.trim()))) {
                return;
            }
        }
        throw new ApiException(HttpStatus.FORBIDDEN, "ORIGIN_FORBIDDEN", "请求来源不被允许");
    }

    private void validateCsrf(HttpServletRequest request) {
        String header = request.getHeader(AuthCookies.CSRF_HEADER);
        String cookie = authCookies.readCsrfToken(request);
        if (!TokenUtil.constantTimeEquals(header, cookie)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CSRF_INVALID", "CSRF 校验失败");
        }
    }

    private static String trimTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
