package com.harrystation.ingest.cleanup;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.common.PageResponse;
import java.time.Instant;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/cleanup-runs")
public class CleanupController {

    private final RetentionCleanupService cleanupService;
    private final AdminAuditService auditService;

    public CleanupController(
        RetentionCleanupService cleanupService,
        AdminAuditService auditService
    ) {
        this.cleanupService = cleanupService;
        this.auditService = auditService;
    }

    @GetMapping
    public PageResponse<CleanupRun> list(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
        @RequestParam(required = false) String taskCode,
        @RequestParam(required = false) String status
    ) {
        return cleanupService.page(
            page, pageSize, sort, direction, from, to, taskCode, status);
    }

    @PostMapping
    public List<CleanupRun> run() {
        List<CleanupRun> runs = cleanupService.runAll();
        long deleted = runs.stream()
            .map(CleanupRun::deletedRows)
            .filter(java.util.Objects::nonNull)
            .mapToLong(Long::longValue)
            .sum();
        auditService.noteSuccess(
            "CLEANUP_RUN",
            "cleanup",
            null,
            "tasks=" + runs.size() + ", deletedRows=" + deleted);
        return runs;
    }
}
