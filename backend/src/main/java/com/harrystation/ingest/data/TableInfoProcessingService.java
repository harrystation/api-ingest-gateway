package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.data.dto.OperationResults;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.metadata.ColumnMetadata;
import com.harrystation.ingest.metadata.TableMetadata;
import com.harrystation.ingest.token.ApiTokenAuthenticator;
import com.harrystation.ingest.token.AuthenticatedApiToken;
import com.harrystation.ingest.token.RuntimeAuthorizationService;
import com.harrystation.ingest.token.RuntimeTokenAuthorization;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class TableInfoProcessingService {

    private static final Logger log = LoggerFactory.getLogger(TableInfoProcessingService.class);
    private static final String OPERATION = "TABLE_INFO";
    private static final String SAFE_TABLE_MESSAGE = "表不存在或无权访问";
    private static final int MAX_SAMPLE_ROWS = 10;
    private static final int MAX_ERROR_MESSAGE_LENGTH = 1000;

    private final ApiTokenAuthenticator tokenAuthenticator;
    private final RuntimeAuthorizationService runtimeAuthorizationService;
    private final TableInfoRequestJsonParser requestParser;
    private final DataSourceRegistry dataSourceRegistry;
    private final PhysicalTableResolver tableResolver;
    private final ReferenceDdlProvider ddlProvider;
    private final SelectSqlExecutor selectExecutor;
    private final ResponseSizeGuard responseSizeGuard;
    private final DataCallLogRepository callLogRepository;

    public TableInfoProcessingService(
        ApiTokenAuthenticator tokenAuthenticator,
        RuntimeAuthorizationService runtimeAuthorizationService,
        TableInfoRequestJsonParser requestParser,
        DataSourceRegistry dataSourceRegistry,
        PhysicalTableResolver tableResolver,
        ReferenceDdlProvider ddlProvider,
        SelectSqlExecutor selectExecutor,
        ResponseSizeGuard responseSizeGuard,
        DataCallLogRepository callLogRepository
    ) {
        this.tokenAuthenticator = tokenAuthenticator;
        this.runtimeAuthorizationService = runtimeAuthorizationService;
        this.requestParser = requestParser;
        this.dataSourceRegistry = dataSourceRegistry;
        this.tableResolver = tableResolver;
        this.ddlProvider = ddlProvider;
        this.selectExecutor = selectExecutor;
        this.responseSizeGuard = responseSizeGuard;
        this.callLogRepository = callLogRepository;
    }

    public TableInfoResult process(
        DataTaskContext context,
        AtomicReference<String> requestIdRef
    ) {
        long executionStarted = System.nanoTime();
        AuthenticatedApiToken token = null;
        String requestId = null;
        String tableName = null;
        Integer returnedRows = 0;
        ApiException failure = null;
        try {
            DataExecutionControl.ensureActiveIfCurrent();
            token = tokenAuthenticator.authenticateById(context.tokenId());
            if (token.dataSourceId() != context.expectedDataSourceId()
                || !token.inputPluginCode().equals(context.expectedPluginCode())) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "TOKEN_CONFIG_CHANGED",
                    "机器 Token 配置已变化，请重新发起请求");
            }
            RuntimeTokenAuthorization authorization = runtimeAuthorizationService.authorize(token);
            TableInfoRequest request = requestParser.parse(context.body());
            requestId = validateRequestId(request.requestId());
            requestIdRef.set(requestId);
            TableIdentity requested = new TableIdentity(request.catalog(), request.schema(), request.table());
            if (requested.table() == null) {
                throw validation("table 不能为空");
            }
            tableName = requested.table();
            runtimeAuthorizationService.requireTableInformation(authorization);
            boolean includeSample = request.includeSample();
            if (includeSample) {
                runtimeAuthorizationService.requireSelectForSample(authorization);
            }

            Connection connection = null;
            try {
                try {
                    connection = dataSourceRegistry.getConnection(token.dataSourceId());
                } catch (ApiException ex) {
                    if ("DATASOURCE_DISABLED".equals(ex.getCode()) || "NOT_FOUND".equals(ex.getCode())) {
                        throw new ApiException(
                            HttpStatus.SERVICE_UNAVAILABLE,
                            "DATASOURCE_UNAVAILABLE",
                            "目标数据源不可用",
                            ex.getSqlState(),
                            ex.getVendorCode());
                    }
                    throw ex;
                } catch (SQLException ex) {
                    throw JdbcErrors.dataConnectionFailed(ex);
                }
                DataExecutionControl.registerConnectionIfCurrent(connection);
                DataExecutionControl.ensureActiveIfCurrent();
                AuthorizedTableResolution resolution = tableResolver.resolveForTableInfo(
                    connection,
                    authorization.dataSource(),
                    authorization.tokenAllowedTables(),
                    authorization.grantAllowedTables(),
                    requested,
                    SAFE_TABLE_MESSAGE,
                    false);
                ResolvedTable table = resolution.table();
                tableName = table.table();
                DataExecutionControl.ensureActiveIfCurrent();
                ReferenceDdlProvider.DdlResult ddl = ddlProvider.describe(
                    connection,
                    authorization.dataSource(),
                    table);
                TableInfoResult.TableInfoSample sample = null;
                if (includeSample) {
                    validateSampleColumns(table);
                    OperationResults.SelectResult selectResult = selectExecutor.execute(
                        connection,
                        table,
                        new SelectPlan(table.columns(), WhereClause.empty(), MAX_SAMPLE_ROWS));
                    sample = new TableInfoResult.TableInfoSample(
                        selectResult.rows(),
                        selectResult.returnedRows(),
                        selectResult.truncated());
                    returnedRows = selectResult.returnedRows();
                }
                DataExecutionControl.ensureActiveIfCurrent();
                TableInfoResult result = new TableInfoResult(
                    OPERATION,
                    new TableMetadata(table.catalog(), table.schema(), table.table(), table.type()),
                    columns(table),
                    primaryKeys(table),
                    ddl.ddl(),
                    ddl.source(),
                    ddl.exact(),
                    includeSample,
                    sample,
                    new TableInfoResult.EffectivePermissions(
                        authorization.effectiveOperations(),
                        authorization.effectiveAllowTableInfo(),
                        resolution.effectiveTables()));
                responseSizeGuard.ensureTableInfoResponse(context.traceId(), requestId, result);
                return result;
            } finally {
                closeQuietly(connection, context.traceId());
            }
        } catch (ApiException ex) {
            failure = ex;
            throw ex;
        } catch (RuntimeException ex) {
            log.error("Table-info processing failed, traceId={}", context.traceId(), ex);
            failure = new ApiException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "服务器内部错误");
            throw failure;
        } finally {
            long finished = System.nanoTime();
            recordLog(
                context,
                token,
                requestId,
                tableName,
                returnedRows,
                executionStarted,
                finished,
                failure);
        }
    }

    private static List<TableInfoResult.TableInfoColumn> columns(ResolvedTable table) {
        List<TableInfoResult.TableInfoColumn> columns = new ArrayList<>(table.columns().size());
        for (ColumnMetadata column : table.columns()) {
            columns.add(new TableInfoResult.TableInfoColumn(
                column.columnName(),
                column.typeName(),
                column.sqlType(),
                column.columnSize(),
                column.decimalDigits(),
                column.nullable(),
                column.defaultValue(),
                column.autoIncrement(),
                column.generated(),
                column.ordinalPosition(),
                table.primaryKeys().contains(column.columnName())));
        }
        return columns;
    }

    private static List<String> primaryKeys(ResolvedTable table) {
        List<String> keys = new ArrayList<>();
        for (ColumnMetadata column : table.columns()) {
            if (table.primaryKeys().contains(column.columnName())) {
                keys.add(column.columnName());
            }
        }
        return keys;
    }

    private static void validateSampleColumns(ResolvedTable table) {
        for (ColumnMetadata column : table.columns()) {
            if (!SelectValueConverter.supports(column)) {
                throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "TYPE_UNSUPPORTED",
                    "列 " + column.columnName() + " 的类型不支持样本返回");
            }
        }
    }

    private void recordLog(
        DataTaskContext context,
        AuthenticatedApiToken token,
        String requestId,
        String tableName,
        Integer returnedRows,
        long executionStarted,
        long finished,
        ApiException failure
    ) {
        try {
            long queueWaitMs = Math.max(0L, (executionStarted - context.enqueuedNanos()) / 1_000_000L);
            long executionMs = Math.max(0L, (finished - executionStarted) / 1_000_000L);
            long durationMs = Math.max(0L, (finished - context.enqueuedNanos()) / 1_000_000L);
            callLogRepository.insert(new DataCallLogEntry(
                context.traceId(),
                requestId,
                context.tokenId(),
                token == null ? context.expectedDataSourceId() : token.dataSourceId(),
                token == null ? context.expectedPluginCode() : token.inputPluginCode(),
                truncate(tableName, 255),
                OPERATION,
                failure == null ? "SUCCESS" : "FAILED",
                null,
                returnedRows,
                null,
                null,
                null,
                queueWaitMs,
                executionMs,
                durationMs,
                failure == null ? null : failure.getSqlState(),
                failure == null ? null : failure.getVendorCode(),
                failure == null ? null : truncate(failure.getCode(), 64),
                failure == null ? null : truncate(failure.getMessage(), MAX_ERROR_MESSAGE_LENGTH)));
        } catch (Exception ex) {
            log.warn("Failed to write table-info call log, traceId={}", context.traceId(), ex);
        }
    }

    private static String validateRequestId(String raw) {
        if (raw == null) {
            return UUID.randomUUID().toString();
        }
        if (raw.isBlank() || raw.length() > 128) {
            throw validation("requestId 必须为 1-128 个字符");
        }
        return raw;
    }

    private static void closeQuietly(Connection connection, String traceId) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException ex) {
            log.warn("Failed to release target connection, traceId={}", traceId, ex);
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private static ApiException validation(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
