package com.harrystation.ingest.config;

import com.harrystation.ingest.common.ApiException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class SystemConfigService {

    private final SystemConfigRepository repository;
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    public SystemConfigService(SystemConfigRepository repository) {
        this.repository = repository;
    }

    public String getString(String key, String defaultValue) {
        String cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        SystemConfigRow row = repository.find(key);
        if (row == null) {
            return defaultValue;
        }
        cache.put(key, row.value());
        return row.value();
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
            cache.remove(row.key());
        }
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
