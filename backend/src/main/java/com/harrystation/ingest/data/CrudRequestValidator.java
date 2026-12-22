package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.dto.DataRequest;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class CrudRequestValidator {

    private final SystemConfigService configService;
    private final StrictJsonValueBinder valueBinder;
    private final WhereClauseBuilder whereClauseBuilder;

    public CrudRequestValidator(
        SystemConfigService configService,
        StrictJsonValueBinder valueBinder,
        WhereClauseBuilder whereClauseBuilder
    ) {
        this.configService = configService;
        this.valueBinder = valueBinder;
        this.whereClauseBuilder = whereClauseBuilder;
    }

    public void validateSelectShape(DataRequest request) {
        requireTable(request);
        if (request.rows() != null || request.values() != null) {
            throw validation("SELECT 不能包含 rows 或 values");
        }
        if (request.columns() == null || request.columns().isEmpty()) {
            throw validation("SELECT columns 不能为空");
        }
        limitFor(request.limit());
    }

    public void validateUpdateShape(DataRequest request) {
        requireTable(request);
        if (request.rows() != null || request.columns() != null || request.limit() != null) {
            throw validation("UPDATE 不能包含 rows、columns 或 limit");
        }
        if (request.values() == null || request.values().isEmpty()) {
            throw validation("UPDATE values 不能为空");
        }
        requireWhere(request);
    }

    public void validateDeleteShape(DataRequest request) {
        requireTable(request);
        if (request.rows() != null
            || request.columns() != null
            || request.values() != null
            || request.limit() != null) {
            throw validation("DELETE 不能包含 rows、columns、values 或 limit");
        }
        requireWhere(request);
    }

    public SelectPlan validateSelect(
        DataRequest request,
        ResolvedTable table,
        DataSourceRecord dataSource
    ) {
        if (request.columns() == null || request.columns().isEmpty()) {
            throw validation("SELECT columns 不能为空");
        }
        List<ColumnMetadata> selected = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String requested : request.columns()) {
            if (requested == null || requested.isBlank()) {
                throw validation("SELECT 列名不能为空");
            }
            ColumnMetadata column = resolveColumn(table, requested);
            if (!seen.add(column.columnName())) {
                throw validation("SELECT 列名重复: " + column.columnName());
            }
            if (!SelectValueConverter.supports(column)) {
                throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "TYPE_UNSUPPORTED",
                    "列 " + column.columnName() + " 的类型不支持 SELECT 返回");
            }
            selected.add(column);
        }
        WhereClause where = whereClauseBuilder.build(table, dataSource, request.where(), false);
        return new SelectPlan(selected, where, limitFor(request.limit()));
    }

    public UpdatePlan validateUpdate(
        DataRequest request,
        ResolvedTable table,
        DataSourceRecord dataSource
    ) {
        Map<String, JsonNode> requestedValues = request.values();
        if (requestedValues == null || requestedValues.isEmpty()) {
            throw validation("UPDATE values 不能为空");
        }
        ZoneId zone = DataSourceTimeZone.of(dataSource);
        List<ColumnMetadata> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map.Entry<String, JsonNode> entry : requestedValues.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                throw validation("UPDATE 列名不能为空");
            }
            ColumnMetadata column = resolveColumn(table, entry.getKey());
            if (!seen.add(column.columnName())) {
                throw validation("UPDATE 列名重复: " + column.columnName());
            }
            if (column.generated()) {
                throw validation("生成列不可修改: " + column.columnName());
            }
            if (table.primaryKeys().contains(column.columnName())) {
                throw validation("主键列不可修改: " + column.columnName());
            }
            columns.add(column);
            values.add(valueBinder.convert(entry.getValue(), column, zone));
        }
        WhereClause where = whereClauseBuilder.build(table, dataSource, request.where(), true);
        return new UpdatePlan(columns, values, where);
    }

    public DeletePlan validateDelete(DataRequest request, ResolvedTable table, DataSourceRecord dataSource) {
        return new DeletePlan(whereClauseBuilder.build(table, dataSource, request.where(), true));
    }

    private static ColumnMetadata resolveColumn(ResolvedTable table, String requested) {
        List<ColumnMetadata> matches = table.findColumns(requested);
        if (matches.isEmpty()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "UNKNOWN_COLUMN",
                "目标表不存在列: " + requested);
        }
        if (matches.size() > 1) {
            throw validation("列标识存在歧义: " + requested);
        }
        return matches.get(0);
    }

    private int limitFor(Integer requested) {
        int maxLimit = Math.max(1, configService.getInt(ConfigKeys.DATA_SELECT_MAX_LIMIT, 1000));
        int defaultLimit = Math.max(1, configService.getInt(ConfigKeys.DATA_SELECT_DEFAULT_LIMIT, 100));
        defaultLimit = Math.min(defaultLimit, maxLimit);
        if (requested == null) {
            return defaultLimit;
        }
        if (requested < 1 || requested > maxLimit) {
            throw validation("SELECT limit 必须在 1-" + maxLimit + " 之间");
        }
        return requested;
    }

    private static void requireTable(DataRequest request) {
        if (request.table() == null || request.table().isBlank()) {
            throw validation("table 不能为空");
        }
    }

    private static void requireWhere(DataRequest request) {
        if (request.where() == null || request.where().isEmpty()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "WHERE_REQUIRED",
                "UPDATE/DELETE 必须提供非空 where");
        }
    }

    private static ApiException validation(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
