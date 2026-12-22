package com.harrystation.ingest.data;

import java.util.Locale;

/**
 * Case-folding rule taken from the target JDBC driver metadata. It is used for
 * both token allowed tables and request table identities so that resolution and
 * authorization always compare the same driver-normalized names.
 */
public enum IdentifierMode {
    UPPER,
    LOWER,
    EXACT;

    public String normalize(String value) {
        if (value == null) {
            return null;
        }
        return switch (this) {
            case UPPER -> value.toUpperCase(Locale.ROOT);
            case LOWER -> value.toLowerCase(Locale.ROOT);
            case EXACT -> value;
        };
    }
}
