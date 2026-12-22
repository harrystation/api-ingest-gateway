package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.dto.DataRequest;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class InsertRequestValidator {

    private final SystemConfigService configService;
    private final StrictJsonValueBinder valueBinder;

    public InsertRequestValidator(
        SystemConfigService configService,
        StrictJsonValueBinder valueBinder
    ) {
        this.configService = configService;
        this.valueBinder = valueBinder;
    }

    public void validateInsertShape(DataRequest request) {
        if (request.table() == null || request.table().isBlank()) {
            throw validation("table 不能为空");
        }
        if (request.columns() != null
            || request.values() != null
            || request.where() != null
            || request.limit() != null) {
            throw validation("INSERT 不能包含 columns、values、where 或 limit");
        }
        if (request.rows() == null || request.rows().isEmpty()) {
            throw validation("rows 不能为空");
        }
        int maxRows = Math.max(1, configService.getInt(ConfigKeys.DATA_MAX_INSERT_ROWS, 1000));
        if (request.rows().size() > maxRows) {
            throw validation("INSERT 行数超过上限: " + maxRows);
        }
        for (int i = 0; i < request.rows().size(); i++) {
            Map<String, JsonNode> row = request.rows().get(i);
            if (row == null || row.isEmpty()) {
                throw validation("INSERT 第 " + (i + 1) + " 行不能为空");
            }
        }
    }

    public ValidatedInsert validateAndBind(
        DataRequest request,
        ResolvedTable table,
        DataSourceRecord dataSource
    ) {
        ZoneId zone = zoneOf(dataSource);
        List<Map<String, Object>> boundRows = new ArrayList<>(request.rows().size());
        Set<String> firstColumns = null;
        for (int rowIndex = 0; rowIndex < request.rows().size(); rowIndex++) {
            Map<String, JsonNode> rawRow = request.rows().get(rowIndex);
            Map<String, Object> bound = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> entry : rawRow.entrySet()) {
                List<ColumnMetadata> matches = table.findColumns(entry.getKey());
                if (matches.isEmpty()) {
                    throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "UNKNOWN_COLUMN",
                        "目标表不存在列: " + entry.getKey());
                }
                if (matches.size() > 1) {
                    throw validation("列标识存在歧义: " + entry.getKey());
                }
                ColumnMetadata column = matches.get(0);
                if (column.generated() || column.autoIncrement()) {
                    throw validation("列不可写入: " + column.columnName());
                }
                if (bound.containsKey(column.columnName())) {
                    throw validation("列名重复: " + column.columnName());
                }
                bound.put(column.columnName(), valueBinder.convert(entry.getValue(), column, zone));
            }
            if (firstColumns == null) {
                firstColumns = new HashSet<>(bound.keySet());
            } else if (!firstColumns.equals(bound.keySet())) {
                throw validation("INSERT 各行必须使用相同字段集合");
            }
            boundRows.add(bound);
        }
        if (firstColumns == null || firstColumns.isEmpty()) {
            throw validation("INSERT 至少需要写入一列");
        }
        for (ColumnMetadata column : table.columns()) {
            if (firstColumns.contains(column.columnName())) {
                continue;
            }
            if (!column.nullable()
                && column.defaultValue() == null
                && !column.autoIncrement()
                && !column.generated()) {
                throw validation("缺少必填列: " + column.columnName());
            }
        }

        List<ColumnMetadata> selectedColumns = new ArrayList<>();
        for (ColumnMetadata column : table.columns()) {
            if (firstColumns.contains(column.columnName())) {
                selectedColumns.add(column);
            }
        }
        List<List<Object>> rows = new ArrayList<>(boundRows.size());
        for (Map<String, Object> bound : boundRows) {
            List<Object> values = new ArrayList<>(selectedColumns.size());
            for (ColumnMetadata column : selectedColumns) {
                values.add(bound.get(column.columnName()));
            }
            rows.add(values);
        }
        return new ValidatedInsert(selectedColumns, rows);
    }

    private static ZoneId zoneOf(DataSourceRecord dataSource) {
        String timezone = dataSource.timezone();
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (DateTimeException ex) {
            throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "TYPE_UNSUPPORTED",
                "数据源时区配置无效");
        }
    }

    private static ApiException validation(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
