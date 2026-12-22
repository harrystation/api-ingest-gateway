package com.harrystation.ingest.data;

public record MutationWriteResult(
    Long affectedRows,
    Boolean affectedRowsReliable
) {
}
