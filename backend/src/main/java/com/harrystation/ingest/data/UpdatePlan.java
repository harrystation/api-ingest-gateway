package com.harrystation.ingest.data;

import com.harrystation.ingest.metadata.ColumnMetadata;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record UpdatePlan(
    List<ColumnMetadata> valueColumns,
    List<Object> values,
    WhereClause where
) {
    public UpdatePlan {
        valueColumns = List.copyOf(valueColumns);
        values = Collections.unmodifiableList(new ArrayList<>(values));
    }
}
