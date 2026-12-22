package com.harrystation.ingest.data;

import com.harrystation.ingest.metadata.ColumnMetadata;
import java.util.List;

public record WhereClause(
    String sql,
    List<ColumnMetadata> parameterColumns,
    List<Object> parameters
) {

    public WhereClause {
        parameterColumns = List.copyOf(parameterColumns);
        parameters = List.copyOf(parameters);
    }

    public static WhereClause empty() {
        return new WhereClause("", List.of(), List.of());
    }
}
