package com.harrystation.ingest.data;

import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.metadata.TableMetadata;
import com.harrystation.ingest.token.TableIdentity;
import java.util.List;
import java.util.Map;

public record TableInfoResult(
    String operation,
    TableMetadata table,
    List<TableInfoColumn> columns,
    List<String> primaryKeys,
    String ddl,
    String ddlSource,
    boolean ddlExact,
    boolean includeSample,
    TableInfoSample sample,
    EffectivePermissions effectivePermissions
) {

    public TableInfoResult {
        columns = List.copyOf(columns);
        primaryKeys = List.copyOf(primaryKeys);
        sample = sample == null ? null : sample;
    }

    public record TableInfoColumn(
        String columnName,
        String typeName,
        int sqlType,
        int columnSize,
        Integer decimalDigits,
        boolean nullable,
        String defaultValue,
        boolean autoIncrement,
        boolean generated,
        int ordinalPosition,
        boolean primaryKey
    ) {
    }

    public record TableInfoSample(
        List<Map<String, Object>> rows,
        int returnedRows,
        boolean truncated
    ) {
        public TableInfoSample {
            rows = List.copyOf(rows);
        }
    }

    public record EffectivePermissions(
        List<DataOperation> allowedOperations,
        boolean allowTableInfo,
        List<TableIdentity> allowedTables
    ) {
        public EffectivePermissions {
            allowedOperations = List.copyOf(allowedOperations);
            allowedTables = List.copyOf(allowedTables);
        }
    }
}
