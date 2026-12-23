package com.harrystation.ingest.audit;

import com.harrystation.ingest.auth.AdminAuthInterceptor;
import com.harrystation.ingest.auth.AuthUser;
import com.harrystation.ingest.common.TraceIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Creates the per-request audit context and, after completion, records a safe
 * fallback entry for admin mutations whose success was not already recorded in
 * the service transaction. Requests that fail always get a failure entry, so a
 * rolled-back success audit cannot disappear.
 */
@Component
public class AdminAuditInterceptor implements HandlerInterceptor {

    private static final String ADMIN_PREFIX = "/api/admin/";
    private static final String ME_TOKEN_PREFIX = "/api/me/tokens";

    private final AdminAuditService auditService;

    public AdminAuditInterceptor(AdminAuditService auditService) {
        this.auditService = auditService;
    }

    @Override
    public boolean preHandle(
        HttpServletRequest request,
        HttpServletResponse response,
        Object handler
    ) {
        AuthUser actor = request.getAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) instanceof AuthUser user
            ? user
            : null;
        Object trace = request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE);
        AdminAuditContext.set(new AdminAuditContext(
            actor,
            request.getRemoteAddr(),
            trace == null ? null : trace.toString()));
        return true;
    }

    @Override
    public void afterCompletion(
        HttpServletRequest request,
        HttpServletResponse response,
        Object handler,
        Exception ex
    ) {
        try {
            AdminAuditContext context = AdminAuditContext.current();
            if (context == null) {
                return;
            }
            String method = request.getMethod();
            if ("GET".equalsIgnoreCase(method)
                || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method)) {
                return;
            }
            String path = request.getRequestURI();
            String[] object = object(path);
            int status = response.getStatus();
            AdminAuditEvent event;
            String result;
            if (status < 400) {
                if (context.successAudited()) {
                    return;
                }
                event = context.pendingSuccess() != null
                    ? context.pendingSuccess()
                    : new AdminAuditEvent(
                        method + " " + path,
                        object[0],
                        object[1],
                        method + " " + path + " -> HTTP " + status);
                result = "SUCCESS";
            } else {
                AdminAuditEvent pending = context.pendingSuccess();
                event = pending == null
                    ? new AdminAuditEvent(
                        method + " " + path,
                        object[0],
                        object[1],
                        method + " " + path + " -> HTTP " + status)
                    : new AdminAuditEvent(
                        pending.action(),
                        pending.objectType(),
                        pending.objectId(),
                        pending.summary() + " -> HTTP " + status);
                result = "FAILED";
            }
            auditService.writeFallback(context, event, result);
        } finally {
            AdminAuditContext.clear();
        }
    }

    private static String[] object(String path) {
        if (path.equals(ME_TOKEN_PREFIX)) {
            return new String[] {"api_token", null};
        }
        if (path.startsWith(ME_TOKEN_PREFIX + "/")) {
            String rest = path.substring(ME_TOKEN_PREFIX.length() + 1);
            if (rest.equals("delete") || rest.equals("page") || rest.isEmpty()) {
                return new String[] {"api_token", null};
            }
            int slash = rest.indexOf('/');
            String id = slash < 0 ? rest : rest.substring(0, slash);
            return new String[] {"api_token", emptyToNull(id)};
        }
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
