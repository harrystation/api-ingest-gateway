package com.harrystation.ingest.data;

import com.harrystation.ingest.metadata.ColumnMetadata;
import java.util.List;

public record SelectPlan(
    List<ColumnMetadata> columns,
    WhereClause where,
    int limit
) {
    public SelectPlan {
        columns = List.copyOf(columns);
    }
}
