package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigRow;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Internal Step 6 configuration publication and observability service.
 * Step 7 can expose this behind its ADMIN controller. Updates are persisted in
 * system_config; dynamic values take effect for new events, restart-only values
 * are reported as such and only change after process restart.
 */
@Service
public class DataRuntimeService {

    private static final Logger log = LoggerFactory.getLogger(DataRuntimeService.class);
    private static final int RELOADABLE_HEADROOM_SECONDS = 5;
    private static final long MIB = 1024L * 1024L;
    private static final java.util.Set<String> RESTART_ONLY = java.util.Set.of(
        ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY,
        ConfigKeys.DATA_EXECUTION_QUEUE_MEMORY_MB,
        ConfigKeys.DATA_INTAKE_MEMORY_MB,
        ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS);

    private static final Map<String, Range> RANGES = new LinkedHashMap<>();

    static {
        RANGES.put(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, new Range(1, 100, 10));
        RANGES.put(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, new Range(0, 1000, 100));
        RANGES.put(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, new Range(1, 120, 30));
        RANGES.put(ConfigKeys.DATA_EXECUTION_QUEUE_MEMORY_MB, new Range(1, 1024, 64));
        RANGES.put(ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, new Range(1, 60, 1));
        RANGES.put(ConfigKeys.DATA_INTAKE_MAX_CONCURRENT, new Range(1, 100, 20));
        RANGES.put(ConfigKeys.DATA_INTAKE_MEMORY_MB, new Range(1, 1024, 64));
        RANGES.put(ConfigKeys.DATA_MAX_JSON_BYTES, new Range(1, 5_242_880, 5_242_880));
        RANGES.put(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, new Range(1, 300, 10));
        RANGES.put(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, new Range(1, 120, 15));
        RANGES.put(ConfigKeys.DATA_SHUTDOWN_DRAIN_SECONDS, new Range(1, 300, 30));
        RANGES.put(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, new Range(1, 600, 50));
    }

    private final SystemConfigService configService;
    private final DataSchedulingSettings settings;
    private final DataExecutionPool executionPool;
    private final DataPlaneMetrics metrics;
    private final DataBodyBudget bodyBudget;
    private final DataSourceRegistry dataSourceRegistry;

    public DataRuntimeService(
        SystemConfigService configService,
        DataSchedulingSettings settings,
        DataExecutionPool executionPool,
        DataPlaneMetrics metrics,
        DataBodyBudget bodyBudget,
        DataSourceRegistry dataSourceRegistry
    ) {
        this.configService = configService;
        this.settings = settings;
        this.executionPool = executionPool;
        this.metrics = metrics;
        this.bodyBudget = bodyBudget;
        this.dataSourceRegistry = dataSourceRegistry;
    }

    public boolean supportsSetting(String key) {
        return RANGES.containsKey(key);
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        Map<String, String> configuration = configurationValues();
        Map<String, String> effective = effectiveValues();
        snapshot.put("configuration", configuration);
        snapshot.put("effectiveConfiguration", effective);
        snapshot.put("pendingRestart", pendingRestart(configuration, effective));
        snapshot.put("restartRequired", restartRequired());
        snapshot.put("draining", executionPool.isDraining());
        snapshot.put("metrics", metrics());
        snapshot.put("connectionPools", dataSourceRegistry.poolMetrics());
        return snapshot;
    }

    /**
     * Current process-effective values for keys read on startup or on each
     * event. These differ from persisted values only for restart-required
     * keys.
     */
    public Map<String, String> effectiveValues() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, Integer.toString(settings.queueCapacity()));
        values.put(
            ConfigKeys.DATA_EXECUTION_QUEUE_MEMORY_MB,
            Long.toString(settings.queueMemoryBytes() / MIB));
        values.put(ConfigKeys.DATA_INTAKE_MEMORY_MB, Long.toString(settings.intakeMemoryBytes() / MIB));
        values.put(
            ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS,
            Integer.toString(settings.asyncTimeoutSeconds()));
        values.put(
            ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY,
            Integer.toString(settings.globalMaxConcurrency()));
        values.put(
            ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS,
            Integer.toString(settings.queueTimeoutSeconds()));
        values.put(ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, Integer.toString(settings.retryAfterSeconds()));
        values.put(ConfigKeys.DATA_INTAKE_MAX_CONCURRENT, Integer.toString(settings.intakeMaxConcurrent()));
        values.put(
            ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS,
            Integer.toString(settings.statementTimeoutSeconds()));
        values.put(
            ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS,
            Integer.toString(settings.executionBudgetSeconds()));
        values.put(
            ConfigKeys.DATA_SHUTDOWN_DRAIN_SECONDS,
            Long.toString(settings.shutdownDrainMillis() / 1000L));
        values.put(
            ConfigKeys.DATA_MAX_JSON_BYTES,
            Integer.toString(Math.max(
                1,
                Math.min(configService.getInt(ConfigKeys.DATA_MAX_JSON_BYTES, 5_242_880), 5_242_880))));
        return values;
    }

    public Map<String, Boolean> pendingRestart() {
        return pendingRestart(configurationValues(), effectiveValues());
    }

    public void update(Map<String, String> values, String updatedBy) {
        if (executionPool.isDraining()) {
            throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "SERVICE_DRAINING",
                "服务停机阶段不允许修改数据执行配置");
        }
        validateChanges(values);
        configService.updateValues(values, updatedBy == null ? "data-runtime" : updatedBy);
        executionPool.refreshConfiguration();
        log.info("Data runtime settings updated: keys={}, updatedBy={}", values.keySet(), updatedBy);
    }

    /**
     * Validate a proposed data-runtime change set without persisting it. The
     * settings center uses this so all keys (data and non-data) share the same
     * hard limits and cross checks.
     */
    public void validateChanges(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "设置项不能为空");
        }
        Map<String, Integer> current = currentValues();
        Map<String, Integer> proposed = new LinkedHashMap<>(current);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            Range range = RANGES.get(entry.getKey());
            if (range == null || entry.getValue() == null) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "不支持的数据执行设置项: " + entry.getKey());
            }
            int parsed;
            try {
                parsed = Integer.parseInt(entry.getValue().trim());
            } catch (NumberFormatException ex) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "设置项类型不正确: " + entry.getKey());
            }
            if (parsed < range.min() || parsed > range.max()) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    entry.getKey() + " 范围为 " + range.min() + "-" + range.max());
            }
            proposed.put(entry.getKey(), parsed);
        }
        // Restart-only values keep their old effective value until process
        // restart. A mixed save must therefore be valid both before restart
        // (old restart-only values + new dynamic values) and after restart
        // (all proposed values).
        Map<String, Integer> beforeRestart = new LinkedHashMap<>(proposed);
        for (String key : RESTART_ONLY) {
            beforeRestart.put(key, current.get(key));
        }
        validateCrossValues(beforeRestart);
        validateCrossValues(proposed);
    }

    private Map<String, String> configurationValues() {
        Map<String, Integer> current = currentValues();
        Map<String, String> configuration = new LinkedHashMap<>();
        for (String key : RANGES.keySet()) {
            configuration.put(key, Integer.toString(current.get(key)));
        }
        return configuration;
    }

    private static Map<String, Boolean> pendingRestart(
        Map<String, String> persisted,
        Map<String, String> effective
    ) {
        Map<String, Boolean> pending = new LinkedHashMap<>();
        for (String key : persisted.keySet()) {
            pending.put(key, !java.util.Objects.equals(persisted.get(key), effective.get(key)));
        }
        return pending;
    }

    private Map<String, Boolean> restartRequired() {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (SystemConfigRow row : configService.list()) {
            if (RANGES.containsKey(row.key())) {
                result.put(row.key(), row.restartRequired());
            }
        }
        return result;
    }

    private Map<String, Integer> currentValues() {
        Map<String, Integer> values = new LinkedHashMap<>();
        for (Map.Entry<String, Range> entry : RANGES.entrySet()) {
            values.put(
                entry.getKey(),
                configService.getInt(entry.getKey(), entry.getValue().defaultValue()));
        }
        return values;
    }

    private static void validateCrossValues(Map<String, Integer> values) {
        int queueTimeout = values.get(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS);
        int executionBudget = values.get(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS);
        int asyncTimeout = values.get(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS);
        if (queueTimeout + executionBudget + RELOADABLE_HEADROOM_SECONDS > asyncTimeout) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "排队超时 + 执行预算 + 响应余量不能超过异步 HTTP 超时");
        }
        long maxBody = values.get(ConfigKeys.DATA_MAX_JSON_BYTES);
        long intakeMemory = values.get(ConfigKeys.DATA_INTAKE_MEMORY_MB) * MIB;
        long queueMemory = values.get(ConfigKeys.DATA_EXECUTION_QUEUE_MEMORY_MB) * MIB;
        if (intakeMemory < maxBody) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "接收内存预算不能小于单请求体上限");
        }
        if (queueMemory < maxBody) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "排队内存预算不能小于单请求体上限");
        }
    }

    private Map<String, Object> metrics() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("intakeActive", metrics.intakeActive());
        result.put("intakeMaxConcurrent", settings.intakeMaxConcurrent());
        result.put("intakeBytes", bodyBudget.intakeBytes());
        result.put("intakeMemoryLimitBytes", bodyBudget.intakeLimitBytes());
        result.put("globalActive", metrics.globalActive());
        result.put("globalMaxConcurrency", settings.globalMaxConcurrency());
        result.put("queueSize", metrics.queueSize());
        result.put("queueBytes", metrics.queueBytes());
        result.put("queueCapacity", settings.queueCapacity());
        result.put("queueMemoryLimitBytes", bodyBudget.retainedLimitBytes());
        result.put("retainedBodyBytes", bodyBudget.retainedBytes());
        result.put("sourceActive", metrics.sourceActive());
        result.put("sourceLimits", executionPool.sourceLimits());
        result.put("executedCount", metrics.executedCount());
        result.put("queueWaitNanosTotal", metrics.queueWaitNanosTotal());
        result.put("executionNanosTotal", metrics.executionNanosTotal());
        result.put("intakeBusyRejections", metrics.intakeBusyRejections());
        result.put("intakeMemoryRejections", metrics.intakeMemoryRejections());
        result.put("payloadTooLargeRejections", metrics.payloadTooLargeRejections());
        result.put("queueFullRejections", metrics.queueFullRejections());
        result.put("queueMemoryRejections", metrics.queueMemoryRejections());
        result.put("queueTimeoutCount", metrics.queueTimeoutCount());
        result.put("sourceQueueCancelCount", metrics.sourceQueueCancelCount());
        result.put("shutdownQueueCancelCount", metrics.shutdownQueueCancelCount());
        result.put("executionTimeoutCount", metrics.executionTimeoutCount());
        result.put("cancellationCount", metrics.cancellationCount());
        result.put("shutdownRemainingQueue", metrics.shutdownRemainingQueue());
        result.put("shutdownRemainingActive", metrics.shutdownRemainingActive());
        return result;
    }

    private record Range(int min, int max, int defaultValue) {
    }
}
