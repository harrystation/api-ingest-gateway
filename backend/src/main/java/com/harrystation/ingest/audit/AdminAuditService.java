package com.harrystation.ingest.audit;

import com.harrystation.ingest.auth.AuthUser;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class AdminAuditService {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditService.class);

    private final AdminAuditRepository repository;

    public AdminAuditService(AdminAuditRepository repository) {
        this.repository = repository;
    }

    public void record(
        AuthUser actor,
        String action,
        String objectType,
        String objectId,
        String result,
        String summary,
        String sourceIp,
        String traceId
    ) {
        try {
            repository.insert(
                actor == null ? null : actor.id(),
                actor == null ? null : actor.username(),
                limit(action, 128),
                limit(objectType, 64),
                limit(objectId, 64),
                limit(result, 16),
                limit(summary, 1000),
                limit(sourceIp, 64),
                limit(traceId, 64));
        } catch (RuntimeException ex) {
            log.warn("Failed to write admin audit log, traceId={}", traceId, ex);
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

    private static String limit(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
