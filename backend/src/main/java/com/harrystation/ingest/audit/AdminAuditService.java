package com.harrystation.ingest.audit;

import com.harrystation.ingest.auth.AuthUser;
import com.harrystation.ingest.common.PageResponse;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AdminAuditService {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditService.class);

    private final AdminAuditRepository repository;
    private final TransactionTemplate fallbackTransaction;

    public AdminAuditService(
        AdminAuditRepository repository,
        PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.fallbackTransaction = new TransactionTemplate(transactionManager);
        this.fallbackTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Records a successful operation inside the current transaction. If that
     * transaction rolls back, the request's after-completion fallback records a
     * failure audit instead.
     */
    public void recordSuccess(
        String action,
        String objectType,
        String objectId,
        String summary
    ) {
        AdminAuditContext context = AdminAuditContext.current();
        if (context == null || context.actor() == null) {
            return;
        }
        AdminAuditEvent event = new AdminAuditEvent(action, objectType, objectId, summary);
        insert(context, event, "SUCCESS");
        context.markSuccessAudited();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        context.rollbackSuccessAudit();
                    }
                }
            });
        }
    }

    /**
     * For operations whose external side effects make a same-transaction audit
     * impractical. The interceptor writes this safe event after completion.
     */
    public void noteSuccess(
        String action,
        String objectType,
        String objectId,
        String summary
    ) {
        AdminAuditContext context = AdminAuditContext.current();
        if (context == null || context.actor() == null) {
            return;
        }
        context.setPendingSuccess(new AdminAuditEvent(action, objectType, objectId, summary));
    }

    public void writeFallback(AdminAuditContext context, AdminAuditEvent event, String result) {
        try {
            fallbackTransaction.executeWithoutResult(status -> {
                insert(context, event, result);
            });
        } catch (RuntimeException ex) {
            log.error(
                "Failed to write admin audit log: action={}, objectType={}, objectId={}, "
                    + "actor={}, result={}, traceId={}",
                event.action(),
                event.objectType(),
                event.objectId(),
                context.actor() == null ? null : context.actor().username(),
                result,
                context.traceId(),
                ex);
        }
    }

    public List<AdminAuditEntry> list(
        int limit,
        String actor,
        String action,
        String result,
        String objectType,
        String objectId
    ) {
        return repository.list(limit, actor, action, result, objectType, objectId);
    }

    public PageResponse<AdminAuditEntry> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        Instant from,
        Instant to,
        String actor,
        String action,
        String result,
        String objectType,
        String objectId
    ) {
        return repository.page(
            page,
            pageSize,
            sort,
            direction,
            from,
            to,
            actor,
            action,
            result,
            objectType,
            objectId);
    }

    private void insert(AdminAuditContext context, AdminAuditEvent event, String result) {
        AuthUser actor = context.actor();
        repository.insert(
            actor == null ? null : actor.id(),
            actor == null ? null : actor.username(),
            limit(event.action(), 128),
            limit(event.objectType(), 64),
            limit(event.objectId(), 64),
            limit(result, 16),
            limit(event.summary(), 1000),
            limit(context.sourceIp(), 64),
            limit(context.traceId(), 64));
    }

    private static String limit(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
