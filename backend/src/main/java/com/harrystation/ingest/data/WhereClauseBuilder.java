package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.WhereCondition;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class WhereClauseBuilder {

    private static final int MAX_CONDITIONS = 20;
    private static final int MAX_IN_VALUES = 100;
    private static final int MAX_PARAMETERS = 500;

    private final StrictJsonValueBinder valueBinder;

    public WhereClauseBuilder(StrictJsonValueBinder valueBinder) {
        this.valueBinder = valueBinder;
    }

    public WhereClause build(
        ResolvedTable table,
        DataSourceRecord dataSource,
        List<WhereCondition> conditions,
        boolean required
    ) {
        if (conditions == null || conditions.isEmpty()) {
            if (required) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "WHERE_REQUIRED",
                    "UPDATE/DELETE 必须提供非空 where");
            }
            return WhereClause.empty();
        }
        if (conditions.size() > MAX_CONDITIONS) {
            throw validation("where 条件数量超过上限: " + MAX_CONDITIONS);
        }
        ZoneId zone = DataSourceTimeZone.of(dataSource);
        List<String> parts = new ArrayList<>();
        List<ColumnMetadata> parameterColumns = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        for (WhereCondition condition : conditions) {
            if (condition == null) {
                throw validation("where 条件不能为空");
            }
            if (condition.op() == null) {
                throw validation("where 操作符不能为空");
            }
            if (condition.column() == null || condition.column().isBlank()) {
                throw validation("where column 不能为空");
            }
            List<ColumnMetadata> matches = table.findColumns(condition.column());
            if (matches.isEmpty()) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "UNKNOWN_COLUMN",
                    "目标表不存在列: " + condition.column());
            }
            if (matches.size() > 1) {
                throw validation("where 列标识存在歧义: " + condition.column());
            }
            ColumnMetadata column = matches.get(0);
            String columnSql = table.sqlColumn(column.columnName());
            switch (condition.op()) {
                case EQ -> {
                    if (condition.values() != null) {
                        throw validation("eq 不能包含 values");
                    }
                    if (condition.value() == null || condition.value().isNull()) {
                        throw validation("eq 值不能为空");
                    }
                    addParameter(column, valueBinder.convert(condition.value(), column, zone),
                        parameterColumns, parameters);
                    parts.add(columnSql + " = ?");
                }
                case IN -> {
                    if (condition.value() != null) {
                        throw validation("in 不能包含 value");
                    }
                    if (condition.values() == null || condition.values().isEmpty()) {
                        throw validation("in values 不能为空");
                    }
                    if (condition.values().size() > MAX_IN_VALUES) {
                        throw validation("in 最多允许 " + MAX_IN_VALUES + " 个值");
                    }
                    StringBuilder sql = new StringBuilder(columnSql).append(" IN (");
                    for (int i = 0; i < condition.values().size(); i++) {
                        JsonNode value = condition.values().get(i);
                        if (value == null || value.isNull()) {
                            throw validation("in values 不能包含 null");
                        }
                        if (i > 0) {
                            sql.append(", ");
                        }
                        sql.append("?");
                        addParameter(column, valueBinder.convert(value, column, zone),
                            parameterColumns, parameters);
                    }
                    parts.add(sql.append(")").toString());
                }
                case IS_NULL -> {
                    rejectValueFields(condition);
                    parts.add(columnSql + " IS NULL");
                }
                case IS_NOT_NULL -> {
                    rejectValueFields(condition);
                    parts.add(columnSql + " IS NOT NULL");
                }
                default -> throw validation("where 操作符不支持");
            }
        }
        return new WhereClause(
            "WHERE " + String.join(" AND ", parts),
            parameterColumns,
            parameters);
    }

    private static void rejectValueFields(WhereCondition condition) {
        if (condition.value() != null || condition.values() != null) {
            throw validation(condition.op().json() + " 不能携带 value 或 values");
        }
    }

    private static void addParameter(
        ColumnMetadata column,
        Object value,
        List<ColumnMetadata> parameterColumns,
        List<Object> parameters
    ) {
        if (parameters.size() >= MAX_PARAMETERS) {
            throw validation("where 绑定参数数量超过上限: " + MAX_PARAMETERS);
        }
        parameterColumns.add(column);
        parameters.add(value);
    }

    private static ApiException validation(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
