package com.harrystation.ingest.config;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.cleanup.CleanupScheduleState;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.DataExecutionPool;
import com.harrystation.ingest.data.DataRuntimeService;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

/**
 * Administration settings center. It exposes registered safe system_config
 * rows, persists multi-key edits with row and global version checks, and
 * reports persisted/default/effective/pending-restart values. Secrets belong in
 * environment variables and are never exposed or editable here.
 */
@Service
public class AdminSettingsService {

    public record Change(String key, String value, Long version) {
    }

    public record SettingView(
        String key,
        String value,
        String defaultValue,
        String effectiveValue,
        String valueType,
        String groupName,
        String description,
        boolean restartRequired,
        boolean dynamic,
        boolean pendingRestart,
        long version,
        String updatedBy,
        Instant updatedAt
    ) {
    }

    public record SettingsSnapshot(
        long version,
        List<SettingView> items
    ) {
    }

    private static final Logger log = LoggerFactory.getLogger(AdminSettingsService.class);
    private static final Pattern SENSITIVE_KEY =
        Pattern.compile("(?i)(password|secret|credential|private[._-]?key|token|api[._-]?key)");

    private final SystemConfigService configService;
    private final DataRuntimeService dataRuntimeService;
    private final DataExecutionPool executionPool;
    private final CleanupScheduleState cleanupScheduleState;
    private final AdminAuditService auditService;
    private final com.harrystation.ingest.driver.JdbcDriverService driverService;

    public AdminSettingsService(
        SystemConfigService configService,
        DataRuntimeService dataRuntimeService,
        DataExecutionPool executionPool,
        CleanupScheduleState cleanupScheduleState,
        AdminAuditService auditService,
        com.harrystation.ingest.driver.JdbcDriverService driverService
    ) {
        this.configService = configService;
        this.dataRuntimeService = dataRuntimeService;
        this.executionPool = executionPool;
        this.cleanupScheduleState = cleanupScheduleState;
        this.auditService = auditService;
        this.driverService = driverService;
    }

    public SettingsSnapshot list() {
        return snapshot();
    }

    public SettingsSnapshot update(List<Change> changes, String updatedBy, long expectedSettingsVersion) {
        configService.withSettingsVersion(expectedSettingsVersion,
            () -> updateLocked(changes, updatedBy, expectedSettingsVersion));
        // Publish scheduling effects only after the DB commit/cache invalidation.
        executionPool.refreshConfiguration();
        return snapshot();
    }

    private void updateLocked(
        List<Change> changes,
        String updatedBy,
        long expectedSettingsVersion
    ) {
        if (changes == null || changes.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "设置项不能为空");
        }
        if (executionPool.isDraining()) {
            throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "SERVICE_DRAINING",
                "服务停机阶段不允许修改运行配置");
        }

        Map<String, SystemConfigRow> rows = new LinkedHashMap<>();
        for (SystemConfigRow row : configService.list()) {
            rows.put(row.key(), row);
        }
        Map<String, String> effective = new HashMap<>();
        for (SystemConfigRow row : rows.values()) {
            effective.put(row.key(), row.value());
        }

        Map<String, String> runtimeChanges = new LinkedHashMap<>();
        List<SystemConfigService.ConfigChange> versioned = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Change change : changes) {
            if (change == null || change.key() == null || change.key().isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "设置项不能为空");
            }
            String key = change.key();
            if (!seen.add(key)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "设置项重复: " + key);
            }
            if (!SettingsCatalog.contains(key)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "未注册的设置项: " + key);
            }
            if (isSensitive(key)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "敏感设置项不允许通过配置中心修改");
            }
            SystemConfigRow row = rows.get(key);
            if (row == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "未知设置项: " + key);
            }
            if (change.value() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "设置项值不能为空: " + key);
            }
            String value = change.value().trim();
            if (dataRuntimeService.supportsSetting(key)) {
                runtimeChanges.put(key, value);
                effective.put(key, value);
            } else {
                effective.put(key, validateNonRuntime(row, value));
            }
            versioned.add(new SystemConfigService.ConfigChange(key, value, change.version()));
        }

        if (!runtimeChanges.isEmpty()) {
            dataRuntimeService.validateChanges(runtimeChanges);
        }
        validateCrossRules(effective);

        String keySummary = String.join(",", seen.stream().sorted().toList());
        configService.updateValuesVersioned(
            versioned,
            updatedBy,
            expectedSettingsVersion,
            () -> auditService.recordSuccess("SETTINGS_UPDATE", "settings", null, "keys=" + keySummary));
        log.info("Admin settings updated: keys={}, updatedBy={}", seen, updatedBy);
    }

    private SettingsSnapshot snapshot() {
        List<SystemConfigRow> rows = configService.list().stream()
            .filter(row -> SettingsCatalog.contains(row.key()))
            .filter(row -> !isSensitive(row.key()))
            .sorted(Comparator.comparing(SystemConfigRow::groupName).thenComparing(SystemConfigRow::key))
            .toList();
        Map<String, String> runtimeEffective = dataRuntimeService.effectiveValues();
        String cleanupCron = cleanupScheduleState.activeCron();
        List<SettingView> items = new ArrayList<>();
        for (SystemConfigRow row : rows) {
            SettingsCatalog.Definition definition = SettingsCatalog.find(row.key());
            String effectiveValue;
            if (ConfigKeys.STORAGE_JDBC_DIR.equals(row.key())) {
                effectiveValue = driverService.activeDriverDirectory();
            } else if (ConfigKeys.CLEANUP_SCHEDULE.equals(row.key())) {
                effectiveValue = cleanupCron;
            } else if (runtimeEffective.containsKey(row.key())) {
                effectiveValue = runtimeEffective.get(row.key());
            } else {
                effectiveValue = row.value();
            }
            boolean pendingRestart = row.restartRequired()
                && !Objects.equals(row.value(), effectiveValue);
            items.add(new SettingView(
                row.key(),
                row.value(),
                definition == null ? null : definition.defaultValue(),
                effectiveValue,
                row.valueType(),
                row.groupName(),
                row.description(),
                row.restartRequired(),
                !row.restartRequired(),
                pendingRestart,
                row.version(),
                row.updatedBy(),
                row.updatedAt()));
        }
        return new SettingsSnapshot(configService.settingsVersion(), items);
    }

    private String validateNonRuntime(SystemConfigRow row, String value) {
        String key = row.key();
        SettingsCatalog.Definition definition = SettingsCatalog.find(key);
        if (definition == null) {
            throw validation("未注册的设置项: " + key);
        }
        if (definition.kind() == SettingsCatalog.ValueKind.BOOL) {
            if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
                throw validation("设置项类型不正确: " + key);
            }
            return Boolean.toString(Boolean.parseBoolean(value));
        }
        if (definition.kind() == SettingsCatalog.ValueKind.INT) {
            int parsed = parseInteger(key, value);
            if (parsed < definition.min() || parsed > definition.max()) {
                throw validation(key + " 范围为 " + definition.min() + "-" + definition.max());
            }
            return Integer.toString(parsed);
        }
        if (ConfigKeys.CLEANUP_SCHEDULE.equals(key)) {
            validateCron(value);
            return value;
        }
        if (ConfigKeys.STORAGE_JDBC_DIR.equals(key)) {
            validateStorageDirectory(value);
            return value;
        }
        throw validation("该设置项不支持在线修改: " + key);
    }

    private static void validateCrossRules(Map<String, String> effective) {
        int selectDefault = integer(effective, ConfigKeys.DATA_SELECT_DEFAULT_LIMIT);
        int selectMax = integer(effective, ConfigKeys.DATA_SELECT_MAX_LIMIT);
        if (selectDefault > selectMax) {
            throw validation("默认 SELECT limit 不能超过最大 limit");
        }
        int poolMax = integer(effective, ConfigKeys.DATASOURCE_POOL_MAX);
        int poolMin = integer(effective, ConfigKeys.DATASOURCE_POOL_MIN);
        int defaultConcurrency = integer(effective, ConfigKeys.DATASOURCE_DEFAULT_CONCURRENCY);
        if (poolMin > poolMax) {
            throw validation("数据源最小空闲连接不能超过最大连接数");
        }
        if (defaultConcurrency > poolMax) {
            throw validation("数据源默认单源并发不能超过默认连接池上限");
        }
    }

    private static int integer(Map<String, String> values, String key) {
        String value = values.get(key);
        if (value == null || value.isBlank()) {
            throw validation("缺少设置项: " + key);
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            throw validation("设置项类型不正确: " + key);
        }
    }

    private static int parseInteger(String key, String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            throw validation("设置项类型不正确: " + key);
        }
    }

    private static void validateCron(String value) {
        try {
            CronExpression.parse(value);
        } catch (IllegalArgumentException ex) {
            throw validation("清理调度 cron 格式不正确");
        }
    }

    private static void validateStorageDirectory(String value) {
        if (value.isBlank()) {
            throw validation("JDBC 驱动存储目录不能为空");
        }
        try {
            Path path = Path.of(value).normalize();
            if (path.isAbsolute() || path.startsWith("..")) {
                throw validation("JDBC 驱动存储目录必须是存储根目录下的相对路径");
            }
        } catch (InvalidPathException ex) {
            throw validation("JDBC 驱动存储目录格式不正确");
        }
    }

    private static boolean isSensitive(String key) {
        return SENSITIVE_KEY.matcher(key).find();
    }

    private static ApiException validation(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
