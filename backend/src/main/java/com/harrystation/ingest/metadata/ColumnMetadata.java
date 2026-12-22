package com.harrystation.ingest.metadata;

public record ColumnMetadata(
    String columnName,
    String typeName,
    int sqlType,
    int columnSize,
    Integer decimalDigits,
    boolean nullable,
    String defaultValue,
    boolean autoIncrement,
    boolean generated,
    int ordinalPosition
) {
}
