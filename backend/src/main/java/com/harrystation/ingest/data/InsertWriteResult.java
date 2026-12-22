package com.harrystation.ingest.data;

public record InsertWriteResult(
    Long affectedRows,
    Boolean affectedRowsReliable
) {
}
