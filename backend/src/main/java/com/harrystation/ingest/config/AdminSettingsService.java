package com.harrystation.ingest.config;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.DataExecutionPool;
import com.harrystation.ingest.data.DataRuntimeService;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

/**
 * Administration settings center. It exposes safe system_config rows, applies
 * the same hard limits as the consuming services, and persists multi-key edits
 * with optimistic version checks. Secrets belong in environment variables and
 * are never exposed or editable through this endpoint.
 */
@Service
public class AdminSettingsService {

    public record Change(String key, String value, Long version) {
    }

    public record IntRule(int min, int max) {
    }

    private static final Logger log = LoggerFactory.getLogger(AdminSettingsService.class);
    private static final Pattern SENSITIVE_KEY =
        Pattern.compile("(?i)(password|secret|credential|private[._-]?key|token|api[._-]?key)");

    private static final Map<String, IntRule> INT_RULES = new LinkedHashMap<>();

    static {
        INT_RULES.put(ConfigKeys.AUTH_ACCESS_TTL_MINUTES, new IntRule(1, 1440));
        INT_RULES.put(ConfigKeys.AUTH_REFRESH_TTL_DAYS, new IntRule(1, 365));
        INT_RULES.put(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, new IntRule(1, 100));
        INT_RULES.put(ConfigKeys.AUTH_LOGIN_LOCK_MINUTES, new IntRule(1, 1440));
        INT_RULES.put(ConfigKeys.DATA_MAX_INSERT_ROWS, new IntRule(1, 10_000));
        INT_RULES.put(ConfigKeys.DATA_SELECT_DEFAULT_LIMIT, new IntRule(1, 1000));
        INT_RULES.put(ConfigKeys.DATA_SELECT_MAX_LIMIT, new IntRule(1, 1000));
        INT_RULES.put(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, new IntRule(1, 5_242_880));
        INT_RULES.put(ConfigKeys.DATASOURCE_DEFAULT_CONCURRENCY, new IntRule(1, 100));
        INT_RULES.put(ConfigKeys.DATASOURCE_POOL_MAX, new IntRule(1, 100));
        INT_RULES.put(ConfigKeys.DATASOURCE_POOL_MIN, new IntRule(0, 100));
        INT_RULES.put(ConfigKeys.DRIVER_UPLOAD_MAX_SIZE_MB, new IntRule(1, 1024));
        INT_RULES.put(ConfigKeys.METADATA_CACHE_TTL_SECONDS, new IntRule(0, 86_400));
        INT_RULES.put(ConfigKeys.LOG_CALL_RETENTION_DAYS, new IntRule(1, 3650));
        INT_RULES.put(ConfigKeys.LOG_AUDIT_RETENTION_DAYS, new IntRule(1, 3650));
        INT_RULES.put(ConfigKeys.CLEANUP_BATCH_SIZE, new IntRule(1, 10_000));
    }

    private final SystemConfigService configService;
    private final DataRuntimeService dataRuntimeService;
    private final DataExecutionPool executionPool;

    public AdminSettingsService(
        SystemConfigService configService,
        DataRuntimeService dataRuntimeService,
        DataExecutionPool executionPool
    ) {
        this.configService = configService;
        this.dataRuntimeService = dataRuntimeService;
        this.executionPool = executionPool;
    }

    public List<SystemConfigRow> list() {
        return configService.list().stream()
            .filter(row -> !isSensitive(row.key()))
            .sorted(Comparator.comparing(SystemConfigRow::groupName).thenComparing(SystemConfigRow::key))
            .toList();
    }

    public List<SystemConfigRow> update(List<Change> changes, String updatedBy) {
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

        List<SystemConfigRow> updated = configService.updateValuesVersioned(versioned, updatedBy);
        if (!runtimeChanges.isEmpty()) {
            executionPool.refreshConfiguration();
        }
        log.info("Admin settings updated: keys={}, updatedBy={}", seen, updatedBy);
        return updated;
    }

    private String validateNonRuntime(SystemConfigRow row, String value) {
        String key = row.key();
        if (ConfigKeys.AUTH_REGISTRATION_ENABLED.equals(key)) {
            if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
                throw validation("设置项类型不正确: " + key);
            }
            return Boolean.toString(Boolean.parseBoolean(value));
        }
        IntRule rule = INT_RULES.get(key);
        if (rule != null) {
            int parsed = parseInteger(key, value);
            if (parsed < rule.min() || parsed > rule.max()) {
                throw validation(key + " 范围为 " + rule.min() + "-" + rule.max());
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
