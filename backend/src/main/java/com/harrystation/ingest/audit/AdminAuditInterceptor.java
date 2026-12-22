package com.harrystation.ingest.audit;

import com.harrystation.ingest.auth.AdminAuthInterceptor;
import com.harrystation.ingest.auth.AuthUser;
import com.harrystation.ingest.common.TraceIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Audits mutating admin requests after completion. The audit record contains
 * method, path, actor, result, source IP and trace id only; request bodies,
 * query strings, tokens and credentials are intentionally never stored.
 */
@Component
public class AdminAuditInterceptor implements HandlerInterceptor {

    private static final String ADMIN_PREFIX = "/api/admin/";

    private final AdminAuditService auditService;

    public AdminAuditInterceptor(AdminAuditService auditService) {
        this.auditService = auditService;
    }

    @Override
    public void afterCompletion(
        HttpServletRequest request,
        HttpServletResponse response,
        Object handler,
        Exception ex
    ) {
        String method = request.getMethod();
        if ("GET".equalsIgnoreCase(method)
            || "HEAD".equalsIgnoreCase(method)
            || "OPTIONS".equalsIgnoreCase(method)) {
            return;
        }
        AuthUser actor = request.getAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) instanceof AuthUser user
            ? user
            : null;
        String path = request.getRequestURI();
        String[] object = object(path);
        int status = response.getStatus();
        String result = status < 400 ? "SUCCESS" : "FAILED";
        String action = method + " " + path;
        String summary = method + " " + path + " -> HTTP " + status;
        Object trace = request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE);
        auditService.record(
            actor,
            action,
            object[0],
            object[1],
            result,
            summary,
            request.getRemoteAddr(),
            trace == null ? null : trace.toString());
    }

    private static String[] object(String path) {
        int index = path.indexOf(ADMIN_PREFIX);
        if (index < 0) {
            return new String[] {null, null};
        }
        String rest = path.substring(index + ADMIN_PREFIX.length());
        int slash = rest.indexOf('/');
        String type = slash < 0 ? rest : rest.substring(0, slash);
        String id = null;
        if (slash >= 0) {
            id = rest.substring(slash + 1);
            int next = id.indexOf('/');
            if (next >= 0) {
                id = id.substring(0, next);
            }
        }
        return new String[] {emptyToNull(type), emptyToNull(id)};
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
