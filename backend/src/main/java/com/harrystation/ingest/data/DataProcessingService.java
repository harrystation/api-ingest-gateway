package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.data.dto.DataRequest;
import com.harrystation.ingest.data.dto.OperationResults;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.input.InputPlugin;
import com.harrystation.ingest.input.InputPluginRegistry;
import com.harrystation.ingest.token.ApiTokenAuthenticator;
import com.harrystation.ingest.token.ApiTokenScopeService;
import com.harrystation.ingest.token.AuthenticatedApiToken;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class DataProcessingService {

    private static final Logger log = LoggerFactory.getLogger(DataProcessingService.class);
    private static final int MAX_ERROR_MESSAGE_LENGTH = 1000;

    private final ApiTokenAuthenticator tokenAuthenticator;
    private final ApiTokenScopeService scopeService;
    private final InputPluginRegistry pluginRegistry;
    private final DataSourceRegistry dataSourceRegistry;
    private final PhysicalTableResolver tableResolver;
    private final InsertRequestValidator requestValidator;
    private final DataWriteTransaction writeTransaction;
    private final InsertSqlWriter insertWriter;
    private final DataCallLogRepository callLogRepository;

    public DataProcessingService(
        ApiTokenAuthenticator tokenAuthenticator,
        ApiTokenScopeService scopeService,
        InputPluginRegistry pluginRegistry,
        DataSourceRegistry dataSourceRegistry,
        PhysicalTableResolver tableResolver,
        InsertRequestValidator requestValidator,
        DataWriteTransaction writeTransaction,
        InsertSqlWriter insertWriter,
        DataCallLogRepository callLogRepository
    ) {
        this.tokenAuthenticator = tokenAuthenticator;
        this.scopeService = scopeService;
        this.pluginRegistry = pluginRegistry;
        this.dataSourceRegistry = dataSourceRegistry;
        this.tableResolver = tableResolver;
        this.requestValidator = requestValidator;
        this.writeTransaction = writeTransaction;
        this.insertWriter = insertWriter;
        this.callLogRepository = callLogRepository;
    }

    public OperationResults.InsertResult process(
        DataTaskContext context,
        AtomicReference<String> requestIdRef
    ) {
        long executionStarted = System.nanoTime();
        AuthenticatedApiToken token = null;
        String requestId = null;
        String operation = null;
        String tableName = null;
        Integer inputRows = null;
        Long affectedRows = null;
        Boolean affectedRowsReliable = null;
        Boolean transactional = null;
        ApiException failure = null;
        try {
            token = tokenAuthenticator.authenticateById(context.tokenId());
            if (token.dataSourceId() != context.expectedDataSourceId()
                || !token.inputPluginCode().equals(context.expectedPluginCode())) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "TOKEN_CONFIG_CHANGED",
                    "机器 Token 配置已变化，请重新发起请求");
            }
            InputPlugin plugin = pluginRegistry.require(token.inputPluginCode());
            DataRequest request = plugin.parse(context.body());
            requestId = validateRequestId(request.requestId());
            requestIdRef.set(requestId);
            operation = request.operation() == null ? null : request.operation().name();
            if (request.operation() == null) {
                throw validation("operation 不能为空");
            }
            if (request.operation() != DataOperation.INSERT) {
                throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "CAPABILITY_UNSUPPORTED",
                    "当前仅支持 INSERT");
            }
            requestValidator.validateInsertShape(request);
            inputRows = request.rows().size();
            tableName = request.table().trim();
            scopeService.requireOperation(token, DataOperation.INSERT);
            DataSourceRecord dataSource = scopeService.requireDataSource(token);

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
                ResolvedTable table = tableResolver.resolveAuthorized(
                    connection,
                    dataSource,
                    token.allowedTables(),
                    new TableIdentity(request.catalog(), request.schema(), request.table()),
                    "Token 未授权该表",
                    false);
                TableTransactionSupport.require(connection, dataSource, table);
                tableName = table.table();
                ValidatedInsert validated = requestValidator.validateAndBind(request, table, dataSource);
                inputRows = validated.rows().size();
                DataWriteTransaction.WriteOutcome<InsertWriteResult> outcome = writeTransaction.execute(
                    connection,
                    dataSource,
                    validated.rows().size(),
                    writeConnection -> insertWriter.write(
                        writeConnection,
                        table,
                        validated.columns(),
                        validated.rows()));
                InsertWriteResult result = outcome.value();
                affectedRows = result.affectedRows();
                affectedRowsReliable = result.affectedRowsReliable();
                transactional = outcome.transactional();
                return new OperationResults.InsertResult(
                    "INSERT",
                    table.table(),
                    inputRows,
                    affectedRows,
                    affectedRowsReliable,
                    transactional);
            } finally {
                closeQuietly(connection, context.traceId());
            }
        } catch (ApiException ex) {
            failure = ex;
            throw ex;
        } catch (RuntimeException ex) {
            log.error("Data processing failed, traceId={}", context.traceId(), ex);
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
                operation,
                tableName,
                inputRows,
                affectedRows,
                affectedRowsReliable,
                transactional,
                executionStarted,
                finished,
                failure);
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

    private void recordLog(
        DataTaskContext context,
        AuthenticatedApiToken token,
        String requestId,
        String operation,
        String tableName,
        Integer inputRows,
        Long affectedRows,
        Boolean affectedRowsReliable,
        Boolean transactional,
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
                truncate(operation, 16),
                failure == null ? "SUCCESS" : "FAILED",
                inputRows,
                null,
                affectedRows == null ? null : Math.toIntExact(affectedRows),
                affectedRowsReliable,
                transactional,
                queueWaitMs,
                executionMs,
                durationMs,
                failure == null ? null : failure.getSqlState(),
                failure == null ? null : failure.getVendorCode(),
                failure == null ? null : truncate(failure.getCode(), 64),
                failure == null ? null : truncate(failure.getMessage(), MAX_ERROR_MESSAGE_LENGTH)));
        } catch (Exception ex) {
            log.warn("Failed to write data call log, traceId={}", context.traceId(), ex);
        }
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
