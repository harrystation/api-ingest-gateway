package com.harrystation.ingest.metadata;

import java.util.List;

public record TableListResponse(
    List<TableMetadata> tables,
    boolean truncated
) {
}
