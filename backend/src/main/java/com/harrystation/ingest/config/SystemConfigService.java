package com.harrystation.ingest.config;

import com.harrystation.ingest.common.ApiException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class SystemConfigService {

    public record ConfigChange(String key, String value, Long version) {
    }

    private final SystemConfigRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final Map<String, String> cache = new ConcurrentHashMap<>();
    private final Object cacheLock = new Object();
    private long cacheGeneration;

    public SystemConfigService(SystemConfigRepository repository, TransactionTemplate transactionTemplate) {
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
    }

    public String getString(String key, String defaultValue) {
        while (true) {
            long generation;
            synchronized (cacheLock) {
                String cached = cache.get(key);
                if (cached != null) return cached;
                generation = cacheGeneration;
            }
            SystemConfigRow row = repository.find(key);
            synchronized (cacheLock) {
                // A query started before a committed update must not refill
                // the invalidated cache with its obsolete database snapshot.
                if (generation != cacheGeneration) continue;
                if (row == null) return defaultValue;
                cache.put(key, row.value());
                return row.value();
            }
        }
    }

    private void invalidateCache() {
        synchronized (cacheLock) {
            cacheGeneration++;
            cache.clear();
        }
    }

    public int getInt(String key, int defaultValue) {
        String value = getString(key, null);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        String value = getString(key, null);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(value.trim());
    }

    /** Serialize complete validation and persistence, not only the UPDATE statements. */
    public void withSettingsVersion(long expected, Runnable action) {
        transactionTemplate.executeWithoutResult(status -> {
            if (repository.lockSettingsVersion() != expected) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT",
                    "设置已被其他操作修改，请刷新后重试");
            }
            // Reload committed values under the shared settings lock.
            invalidateCache();
            action.run();
        });
    }

    private void invalidateAfterCommit() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() { invalidateCache(); }
                });
        } else { invalidateCache(); }
    }

    public List<SystemConfigRow> list() {
        return repository.findAll();
    }

    public void updateValues(Map<String, String> values, String updatedBy) {
        if (values == null || values.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "设置项不能为空");
        }
        for (Map.Entry<String, String> entry : values.entrySet()) {
            SystemConfigRow row = repository.find(entry.getKey());
            if (row == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "未知设置项: " + entry.getKey());
            }
            String normalized = normalize(row, entry.getValue());
            repository.updateValue(row.key(), normalized, updatedBy);
            invalidateCache();
        }
    }

    /**
     * Versioned, atomic multi-key update used by the administration settings
     * center. All expected versions and value types are checked before any row
     * is updated; the actual updates run in one transaction.
     */
    public List<SystemConfigRow> updateValuesVersioned(
        List<ConfigChange> changes,
        String updatedBy,
        long expectedSettingsVersion
    ) {
        return updateValuesVersioned(changes, updatedBy, expectedSettingsVersion, () -> {
        });
    }

    /**
     * Versioned, atomic multi-key update used by the administration settings
     * center. The global settings version row is locked first, so two admins
     * updating different keys cannot both commit a combination that violates
     * the final cross constraints. The optional callback runs inside the same
     * transaction (used for the success audit record).
     */
    public List<SystemConfigRow> updateValuesVersioned(
        List<ConfigChange> changes,
        String updatedBy,
        long expectedSettingsVersion,
        Runnable inTransaction
    ) {
        if (changes == null || changes.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "设置项不能为空");
        }
        String actor = updatedBy == null || updatedBy.isBlank() ? "system" : updatedBy;
        Map<String, String> normalized = new LinkedHashMap<>();
        Map<String, Long> expectedVersions = new LinkedHashMap<>();
        for (ConfigChange change : changes) {
            if (change == null || change.key() == null || change.key().isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "设置项不能为空");
            }
            if (normalized.containsKey(change.key())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "设置项重复: " + change.key());
            }
            SystemConfigRow row = repository.find(change.key());
            if (row == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "未知设置项: " + change.key());
            }
            if (change.version() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "设置项缺少版本: " + change.key());
            }
            if (row.version() != change.version()) {
                throw versionConflict(change.key());
            }
            normalized.put(row.key(), normalize(row, change.value()));
            expectedVersions.put(row.key(), change.version());
        }
        transactionTemplate.executeWithoutResult(status -> {
            long lockedVersion = repository.lockSettingsVersion();
            if (lockedVersion != expectedSettingsVersion) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "VERSION_CONFLICT",
                    "设置已被其他操作修改，请刷新后重试");
            }
            for (Map.Entry<String, String> entry : normalized.entrySet()) {
                int updated = repository.updateValueIfVersion(
                    entry.getKey(),
                    entry.getValue(),
                    actor,
                    expectedVersions.get(entry.getKey()));
                if (updated == 0) {
                    throw versionConflict(entry.getKey());
                }
            }
            if (repository.incrementSettingsVersion(lockedVersion) == 0) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "VERSION_CONFLICT",
                    "设置已被其他操作修改，请刷新后重试");
            }
            if (inTransaction != null) {
                inTransaction.run();
            }
        });
        invalidateAfterCommit();
        List<SystemConfigRow> result = new ArrayList<>();
        for (String key : normalized.keySet()) {
            SystemConfigRow row = repository.find(key);
            if (row != null) {
                result.add(row);
            }
        }
        return result;
    }

    public long settingsVersion() {
        return repository.settingsVersion();
    }

    private static ApiException versionConflict(String key) {
        return new ApiException(
            HttpStatus.CONFLICT,
            "VERSION_CONFLICT",
            "设置项已被其他操作修改: " + key);
    }

    private static String normalize(SystemConfigRow row, String raw) {
        if (raw == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "设置项值不能为空: " + row.key());
        }
        String value = raw.trim();
        try {
            switch (row.valueType()) {
                case "INT" -> {
                    int parsed = Integer.parseInt(value);
                    return Integer.toString(parsed);
                }
                case "BOOL" -> {
                    if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
                        throw new NumberFormatException();
                    }
                    return Boolean.toString(Boolean.parseBoolean(value));
                }
                default -> {
                    if (value.length() > 1000) {
                        throw new ApiException(HttpStatus.BAD_REQUEST, "设置项值过长: " + row.key());
                    }
                    return value;
                }
            }
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "设置项类型不正确: " + row.key());
        }
    }
}
