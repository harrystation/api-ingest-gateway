package com.harrystation.ingest.common;

import java.util.Map;
import org.springframework.jdbc.support.KeyHolder;

public final class GeneratedKeys {

    private GeneratedKeys() {
    }

    public static long requireLongId(KeyHolder keyHolder) {
        Map<String, Object> keys = keyHolder.getKeys();
        if (keys != null) {
            Object id = keys.get("ID");
            if (!(id instanceof Number)) {
                id = keys.get("id");
            }
            if (!(id instanceof Number)) {
                id = keys.get("GENERATED_KEY");
            }
            if (id instanceof Number number) {
                return number.longValue();
            }
            Number onlyNumber = null;
            for (Object value : keys.values()) {
                if (value instanceof Number number) {
                    if (onlyNumber != null) {
                        onlyNumber = null;
                        break;
                    }
                    onlyNumber = number;
                }
            }
            if (onlyNumber != null) {
                return onlyNumber.longValue();
            }
        }
        throw new IllegalStateException("未返回自增主键");
    }
}
