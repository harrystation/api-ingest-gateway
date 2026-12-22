package com.harrystation.ingest.data;

import com.harrystation.ingest.metadata.ColumnMetadata;
import java.util.List;

public record ValidatedInsert(
    List<ColumnMetadata> columns,
    List<List<Object>> rows
) {
    public ValidatedInsert {
        columns = List.copyOf(columns);
        rows = rows.stream().map(List::copyOf).toList();
    }
}
