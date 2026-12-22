package com.harrystation.ingest.metadata;

import java.util.List;

public record ColumnListResponse(
    List<ColumnMetadata> columns
) {
}
