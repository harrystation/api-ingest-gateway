package com.harrystation.ingest.token;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Structured target table identity. Omitted catalog/schema values normalize to
 * null and are matched exactly (including null); no value is interpreted as a
 * wildcard.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record TableIdentity(
    String catalog,
    String schema,
    String table
) {
    public TableIdentity {
        catalog = normalize(catalog);
        schema = normalize(schema);
        table = normalize(table);
    }

    public static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
