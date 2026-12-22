package com.harrystation.ingest.audit;

import com.harrystation.ingest.auth.AuthUser;
import java.util.concurrent.atomic.AtomicBoolean;

/** Per-admin-request audit context, stored on the request thread. */
public final class AdminAuditContext {

    private static final ThreadLocal<AdminAuditContext> CURRENT = new ThreadLocal<>();

    private final AuthUser actor;
    private final String sourceIp;
    private final String traceId;
    private final AtomicBoolean successAudited = new AtomicBoolean();
    private volatile AdminAuditEvent pendingSuccess;

    public AdminAuditContext(AuthUser actor, String sourceIp, String traceId) {
        this.actor = actor;
        this.sourceIp = sourceIp;
        this.traceId = traceId;
    }

    public static AdminAuditContext current() {
        return CURRENT.get();
    }

    public static void set(AdminAuditContext context) {
        CURRENT.set(context);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public AuthUser actor() {
        return actor;
    }

    public String sourceIp() {
        return sourceIp;
    }

    public String traceId() {
        return traceId;
    }

    public void markSuccessAudited() {
        successAudited.set(true);
    }

    public boolean successAudited() {
        return successAudited.get();
    }

    public void rollbackSuccessAudit() {
        successAudited.set(false);
    }

    public void setPendingSuccess(AdminAuditEvent event) {
        this.pendingSuccess = event;
    }

    public AdminAuditEvent pendingSuccess() {
        return pendingSuccess;
    }
}
