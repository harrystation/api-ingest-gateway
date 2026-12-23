package com.harrystation.ingest.data;

import com.harrystation.ingest.metadata.ColumnMetadata;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A target table resolved from real database metadata. SQL must be generated
 * from this object (actual identifiers and qualification), never from the
 * client's request strings.
 */
public record ResolvedTable(
    String catalog,
    String schema,
    String table,
    String type,
    String qualifiedTableSql,
    String identifierQuote,
    IdentifierMode identifierMode,
    List<ColumnMetadata> columns,
    Set<String> primaryKeys
) {

    public ResolvedTable(
        String catalog,
        String schema,
        String table,
        String type,
        String qualifiedTableSql,
        String identifierQuote,
        IdentifierMode identifierMode,
        List<ColumnMetadata> columns
    ) {
        this(catalog, schema, table, type, qualifiedTableSql, identifierQuote, identifierMode, columns, Set.of());
    }

    public ResolvedTable {
        columns = List.copyOf(columns);
        primaryKeys = primaryKeys == null ? Set.of() : java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(primaryKeys));
    }

    /** JDBC KEY_SEQ order; membership checks continue using primaryKeys(). */
    public List<String> primaryKeyColumns() {
        return List.copyOf(primaryKeys);
    }

    public PhysicalTableKey key() {
        return new PhysicalTableKey(catalog, schema, table);
    }

    public List<ColumnMetadata> findColumns(String requestedName) {
        if (requestedName == null || requestedName.isBlank()) {
            return List.of();
        }
        String requested = identifierMode.normalize(requestedName.trim());
        List<ColumnMetadata> matches = new ArrayList<>();
        for (ColumnMetadata column : columns) {
            if (requested.equals(identifierMode.normalize(column.columnName()))) {
                matches.add(column);
            }
        }
        return matches;
    }

    public String sqlColumn(String actualName) {
        return quote(actualName);
    }

    private String quote(String identifier) {
        if (identifier == null) {
            return null;
        }
        if (identifierQuote == null || identifierQuote.isEmpty()) {
            return identifier;
        }
        return identifierQuote + identifier.replace(identifierQuote, identifierQuote + identifierQuote)
            + identifierQuote;
    }
}
