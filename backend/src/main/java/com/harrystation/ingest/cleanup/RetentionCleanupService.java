package com.harrystation.ingest.cleanup;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RetentionCleanupService {

    private static final Logger log = LoggerFactory.getLogger(RetentionCleanupService.class);

    private final CleanupRunRepository repository;
    private final SystemConfigService configService;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();

    public RetentionCleanupService(
        CleanupRunRepository repository,
        SystemConfigService configService,
        Clock clock
    ) {
        this.repository = repository;
        this.configService = configService;
        this.clock = clock;
    }

    public List<CleanupRun> runAll() {
        if (!running.compareAndSet(false, true)) {
            throw new ApiException(
                HttpStatus.CONFLICT,
                "CLEANUP_RUNNING",
                "清理任务正在运行");
        }
        try {
            List<CleanupRun> results = new ArrayList<>();
            results.add(runTask("data_call_log", ConfigKeys.LOG_CALL_RETENTION_DAYS));
            results.add(runTask("ingest_log", ConfigKeys.LOG_CALL_RETENTION_DAYS));
            results.add(runTask("admin_audit_log", ConfigKeys.LOG_AUDIT_RETENTION_DAYS));
            return results;
        } finally {
            running.set(false);
        }
    }

    public List<CleanupRun> list(int limit) {
        return repository.list(limit);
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

    private CleanupRun runTask(String taskCode, String retentionKey) {
        int retentionDays = Math.max(1, configService.getInt(retentionKey, 30));
        int batchSize = Math.max(1, configService.getInt(ConfigKeys.CLEANUP_BATCH_SIZE, 1000));
        Instant started = clock.instant();
        long runId = repository.start(taskCode, started);
        try {
            Instant cutoff = started.minus(Duration.ofDays(retentionDays));
            int deleted = repository.deleteOlderThan(taskCode, cutoff, batchSize);
            Instant finished = clock.instant();
            repository.finish(runId, finished, (long) deleted, "SUCCESS", null);
            log.info("Cleanup task finished: taskCode={}, deletedRows={}, retentionDays={}",
                taskCode, deleted, retentionDays);
            return new CleanupRun(runId, taskCode, started, finished, (long) deleted, "SUCCESS", null);
        } catch (RuntimeException ex) {
            Instant finished = clock.instant();
            String safeMessage = "清理任务执行失败: " + ex.getClass().getSimpleName();
            try {
                repository.finish(runId, finished, null, "FAILED", safeMessage);
            } catch (RuntimeException finishEx) {
                log.warn("Failed to mark cleanup run failed: runId={}", runId, finishEx);
            }
            log.error("Cleanup task failed: taskCode={}", taskCode, ex);
            return new CleanupRun(runId, taskCode, started, finished, null, "FAILED", safeMessage);
        }
    }
}
