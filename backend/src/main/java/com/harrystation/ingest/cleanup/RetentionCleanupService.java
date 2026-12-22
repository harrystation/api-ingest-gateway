package com.harrystation.ingest.cleanup;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RetentionCleanupService {

    private static final Logger log = LoggerFactory.getLogger(RetentionCleanupService.class);
    private static final int DEFAULT_MAX_BATCHES = 100;
    private static final Duration DEFAULT_MAX_DURATION = Duration.ofSeconds(60);
    private static final int DEFAULT_CLEANUP_RUN_RETENTION_DAYS = 365;

    private final CleanupRunRepository repository;
    private final SystemConfigService configService;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private final int maxBatches;
    private final Duration maxDuration;
    private final int cleanupRunRetentionDays;

    @Autowired
    public RetentionCleanupService(
        CleanupRunRepository repository,
        SystemConfigService configService,
        Clock clock
    ) {
        this(
            repository,
            configService,
            clock,
            DEFAULT_MAX_BATCHES,
            DEFAULT_MAX_DURATION,
            DEFAULT_CLEANUP_RUN_RETENTION_DAYS);
    }

    RetentionCleanupService(
        CleanupRunRepository repository,
        SystemConfigService configService,
        Clock clock,
        int maxBatches,
        Duration maxDuration,
        int cleanupRunRetentionDays
    ) {
        this.repository = repository;
        this.configService = configService;
        this.clock = clock;
        this.maxBatches = Math.max(1, maxBatches);
        this.maxDuration = maxDuration == null || maxDuration.isNegative() || maxDuration.isZero()
            ? DEFAULT_MAX_DURATION
            : maxDuration;
        this.cleanupRunRetentionDays = Math.max(1, cleanupRunRetentionDays);
    }

    public List<CleanupRun> runAll() {
        if (!running.compareAndSet(false, true)) {
            throw new ApiException(
                HttpStatus.CONFLICT,
                "CLEANUP_RUNNING",
                "清理任务正在运行");
        }
        try {
            Instant runStartedAt = clock.instant();
            int batchSize = Math.max(1, configService.getInt(ConfigKeys.CLEANUP_BATCH_SIZE, 1000));
            int callRetentionDays = Math.max(
                1,
                configService.getInt(ConfigKeys.LOG_CALL_RETENTION_DAYS, 30));
            int auditRetentionDays = Math.max(
                1,
                configService.getInt(ConfigKeys.LOG_AUDIT_RETENTION_DAYS, 90));
            List<CleanupRun> results = new ArrayList<>();
            results.add(runTask(
                "data_call_log",
                false,
                runStartedAt.minus(callRetentionDays, ChronoUnit.DAYS),
                batchSize,
                runStartedAt));
            results.add(runTask(
                "ingest_log",
                false,
                runStartedAt.minus(callRetentionDays, ChronoUnit.DAYS),
                batchSize,
                runStartedAt));
            results.add(runTask(
                "admin_audit_log",
                false,
                runStartedAt.minus(auditRetentionDays, ChronoUnit.DAYS),
                batchSize,
                runStartedAt));
            results.add(runTask(
                "cleanup_run",
                true,
                runStartedAt.minus(cleanupRunRetentionDays, ChronoUnit.DAYS),
                batchSize,
                runStartedAt));
            return results;
        } finally {
            running.set(false);
        }
    }

    public List<CleanupRun> list(int limit) {
        return repository.list(limit);
    }

    public PageResponse<CleanupRun> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        Instant from,
        Instant to,
        String taskCode,
        String status
    ) {
        return repository.page(page, pageSize, sort, direction, from, to, taskCode, status);
    }

    public boolean isRunning() {
        return running.get();
    }

    public void runScheduled() {
        try {
            runAll();
        } catch (ApiException ex) {
            if ("CLEANUP_RUNNING".equals(ex.getCode())) {
                log.debug("Scheduled cleanup skipped because another run is active");
            } else {
                log.error("Scheduled cleanup failed", ex);
            }
        } catch (RuntimeException ex) {
            log.error("Scheduled cleanup failed", ex);
        }
    }

    private CleanupRun runTask(
        String taskCode,
        boolean cleanupHistory,
        Instant cutoff,
        int batchSize,
        Instant runStartedAt
    ) {
        Instant started = clock.instant();
        long runId = repository.start(taskCode, started);
        BatchOutcome outcome = new BatchOutcome();
        try {
            long deadlineMillis = started.toEpochMilli() + maxDuration.toMillis();
            while (outcome.batches < maxBatches && clock.millis() < deadlineMillis) {
                List<Long> ids = cleanupHistory
                    ? repository.findExpiredCleanupRunIds(cutoff, batchSize)
                    : repository.findExpiredIds(taskCode, cutoff, batchSize);
                if (ids.isEmpty()) {
                    outcome.complete = true;
                    break;
                }
                int deleted = cleanupHistory
                    ? repository.deleteCleanupRunIds(ids)
                    : repository.deleteByIds(taskCode, ids);
                outcome.deleted += deleted;
                outcome.batches++;
                if (deleted == 0) {
                    outcome.complete = true;
                    break;
                }
            }
            if (!outcome.complete
                && (outcome.batches >= maxBatches || clock.millis() >= deadlineMillis)) {
                outcome.complete = false;
            }
            Instant finished = clock.instant();
            String status = outcome.complete ? "SUCCESS" : "PARTIAL";
            String safeMessage = outcome.complete ? null : "达到单次清理批次/时间预算";
            repository.finish(runId, finished, (long) outcome.deleted, status, safeMessage);
            log.info(
                "Cleanup task finished: taskCode={}, status={}, deletedRows={}, batches={}, runStartedAt={}",
                taskCode,
                status,
                outcome.deleted,
                outcome.batches,
                runStartedAt);
            return new CleanupRun(
                runId,
                taskCode,
                started,
                finished,
                (long) outcome.deleted,
                status,
                safeMessage);
        } catch (RuntimeException ex) {
            Instant finished = clock.instant();
            String safeMessage = "清理任务执行失败: " + ex.getClass().getSimpleName();
            try {
                repository.finish(runId, finished, (long) outcome.deleted, "FAILED", safeMessage);
            } catch (RuntimeException finishEx) {
                log.warn("Failed to mark cleanup run failed: runId={}", runId, finishEx);
            }
            log.error("Cleanup task failed: taskCode={}, deletedRows={}", taskCode, outcome.deleted, ex);
            return new CleanupRun(
                runId,
                taskCode,
                started,
                finished,
                (long) outcome.deleted,
                "FAILED",
                safeMessage);
        }
    }

    private static final class BatchOutcome {
        private int deleted;
        private int batches;
        private boolean complete;
    }
}
