package com.harrystation.ingest.auth;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.ErrorResponse;
import com.harrystation.ingest.common.TraceIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.databind.ObjectMapper;

@Component
public class AdminAuthInterceptor implements HandlerInterceptor {

    public static final String CURRENT_USER_ATTRIBUTE = "auth.currentUser";

    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    public AdminAuthInterceptor(
        JwtService jwtService,
        UserRepository userRepository,
        ObjectMapper objectMapper
    ) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(
        HttpServletRequest request,
        HttpServletResponse response,
        Object handler
    ) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            writeError(request, response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHENTICATED", "请先登录");
            return false;
        }
        JwtService.Claims claims;
        try {
            claims = jwtService.parseAccessToken(authorization.substring("Bearer ".length()).trim());
        } catch (ApiException ex) {
            writeError(request, response, ex.getStatus().value(), ex.getCode(), ex.getMessage());
            return false;
        }
        UserRecord user = userRepository.findById(claims.userId()).orElse(null);
        if (user == null || !user.enabled() || user.tokenVersion() != claims.tokenVersion()) {
            writeError(request, response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHENTICATED", "登录已失效，请重新登录");
            return false;
        }
        String uri = request.getRequestURI();
        boolean adminPath = uri.equals("/api/admin") || uri.startsWith("/api/admin/");
        boolean mePath = uri.equals("/api/me") || uri.startsWith("/api/me/");
        if (adminPath && !user.isAdmin()) {
            writeError(request, response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "需要管理员权限");
            return false;
        }
        if (mePath && !"USER".equalsIgnoreCase(user.role())) {
            writeError(request, response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "仅普通用户可访问");
            return false;
        }
        if ((adminPath || mePath) && user.mustChangePassword()) {
            writeError(request, response, HttpServletResponse.SC_FORBIDDEN, "PASSWORD_CHANGE_REQUIRED", "请先修改初始密码");
            return false;
        }
        request.setAttribute(
            CURRENT_USER_ATTRIBUTE,
            new AuthUser(user.id(), user.username(), user.role(), user.tokenVersion(), user.mustChangePassword()));
        return true;
    }

    @Override
    public void afterCompletion(
        HttpServletRequest request,
        HttpServletResponse response,
        Object handler,
        Exception ex
    ) {
        request.removeAttribute(CURRENT_USER_ATTRIBUTE);
    }

    private void writeError(
        HttpServletRequest request,
        HttpServletResponse response,
        int status,
        String code,
        String message
    ) throws Exception {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        Object traceId = request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE);
        objectMapper.writeValue(
            response.getWriter(),
            new ErrorResponse(code, message, traceId == null ? null : traceId.toString()));
    }
}
