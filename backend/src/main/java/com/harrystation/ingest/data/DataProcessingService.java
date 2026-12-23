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
import com.harrystation.ingest.token.AuthenticatedApiToken;
import com.harrystation.ingest.token.RuntimeAuthorizationService;
import com.harrystation.ingest.token.RuntimeTokenAuthorization;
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
    private final RuntimeAuthorizationService runtimeAuthorizationService;
    private final InputPluginRegistry pluginRegistry;
    private final DataSourceRegistry dataSourceRegistry;
    private final PhysicalTableResolver tableResolver;
    private final InsertRequestValidator insertRequestValidator;
    private final CrudRequestValidator crudRequestValidator;
    private final DataWriteTransaction writeTransaction;
    private final InsertSqlWriter insertWriter;
    private final SelectSqlExecutor selectExecutor;
    private final MutationSqlExecutor mutationExecutor;
    private final ResponseSizeGuard responseSizeGuard;
    private final DataCallLogRepository callLogRepository;

    public DataProcessingService(
        ApiTokenAuthenticator tokenAuthenticator,
        RuntimeAuthorizationService runtimeAuthorizationService,
        InputPluginRegistry pluginRegistry,
        DataSourceRegistry dataSourceRegistry,
        PhysicalTableResolver tableResolver,
        InsertRequestValidator insertRequestValidator,
        CrudRequestValidator crudRequestValidator,
        DataWriteTransaction writeTransaction,
        InsertSqlWriter insertWriter,
        SelectSqlExecutor selectExecutor,
        MutationSqlExecutor mutationExecutor,
        ResponseSizeGuard responseSizeGuard,
        DataCallLogRepository callLogRepository
    ) {
        this.tokenAuthenticator = tokenAuthenticator;
        this.runtimeAuthorizationService = runtimeAuthorizationService;
        this.pluginRegistry = pluginRegistry;
        this.dataSourceRegistry = dataSourceRegistry;
        this.tableResolver = tableResolver;
        this.insertRequestValidator = insertRequestValidator;
        this.crudRequestValidator = crudRequestValidator;
        this.writeTransaction = writeTransaction;
        this.insertWriter = insertWriter;
        this.selectExecutor = selectExecutor;
        this.mutationExecutor = mutationExecutor;
        this.responseSizeGuard = responseSizeGuard;
        this.callLogRepository = callLogRepository;
    }

    public OperationResults.OperationResult process(
        DataTaskContext context,
        AtomicReference<String> requestIdRef
    ) {
        long executionStarted = System.nanoTime();
        AuthenticatedApiToken token = null;
        String requestId = null;
        String operation = null;
        String tableName = null;
        Integer inputRows = null;
        Integer returnedRows = null;
        Long affectedRows = null;
        Boolean affectedRowsReliable = null;
        Boolean transactional = null;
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
            InputPlugin plugin = pluginRegistry.require(token.inputPluginCode());
            DataRequest request = plugin.parse(context.body());
            requestId = validateRequestId(request.requestId());
            requestIdRef.set(requestId);
            operation = request.operation() == null ? null : request.operation().name();
            if (request.operation() == null) {
                throw validation("operation 不能为空");
            }
            tableName = request.table() == null ? null : request.table().trim();
            switch (request.operation()) {
                case INSERT -> {
                    insertRequestValidator.validateInsertShape(request);
                    inputRows = request.rows().size();
                }
                case SELECT -> crudRequestValidator.validateSelectShape(request);
                case UPDATE -> crudRequestValidator.validateUpdateShape(request);
                case DELETE -> crudRequestValidator.validateDeleteShape(request);
            }
            runtimeAuthorizationService.requireOperation(authorization, request.operation());
            DataSourceRecord dataSource = authorization.dataSource();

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
                ResolvedTable table = tableResolver.resolveAuthorized(
                    connection,
                    dataSource,
                    authorization.tokenAllowedTables(),
                    authorization.grantAllowedTables(),
                    new TableIdentity(request.catalog(), request.schema(), request.table()),
                    "表不存在或无权访问",
                    false);
                if (request.operation() != DataOperation.SELECT) {
                    TableTransactionSupport.require(connection, dataSource, table);
                }
                DataExecutionControl.ensureActiveIfCurrent();
                tableName = table.table();
                OperationResults.OperationResult result = switch (request.operation()) {
                    case INSERT -> {
                        ValidatedInsert validated = insertRequestValidator.validateAndBind(
                            request, table, dataSource);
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
                        InsertWriteResult insertResult = outcome.value();
                        affectedRows = insertResult.affectedRows();
                        affectedRowsReliable = insertResult.affectedRowsReliable();
                        transactional = outcome.transactional();
                        yield new OperationResults.InsertResult(
                            "INSERT",
                            table.table(),
                            inputRows,
                            affectedRows,
                            affectedRowsReliable,
                            transactional);
                    }
                    case SELECT -> {
                        SelectPlan plan = crudRequestValidator.validateSelect(request, table, dataSource);
                        OperationResults.SelectResult selectResult = selectExecutor.execute(connection, table, plan);
                        responseSizeGuard.ensureSelectResponse(context.traceId(), requestId, selectResult);
                        returnedRows = selectResult.returnedRows();
                        yield selectResult;
                    }
                    case UPDATE -> {
                        UpdatePlan plan = crudRequestValidator.validateUpdate(request, table, dataSource);
                        DataWriteTransaction.WriteOutcome<MutationWriteResult> outcome = writeTransaction.executeSingleDml(
                            connection,
                            dataSource,
                            writeConnection -> mutationExecutor.update(writeConnection, table, plan));
                        MutationWriteResult mutationResult = outcome.value();
                        affectedRows = mutationResult.affectedRows();
                        affectedRowsReliable = mutationResult.affectedRowsReliable();
                        transactional = outcome.transactional();
                        yield new OperationResults.MutationResult(
                            "UPDATE",
                            table.table(),
                            affectedRows,
                            affectedRowsReliable,
                            transactional);
                    }
                    case DELETE -> {
                        DeletePlan plan = crudRequestValidator.validateDelete(request, table, dataSource);
                        DataWriteTransaction.WriteOutcome<MutationWriteResult> outcome = writeTransaction.executeSingleDml(
                            connection,
                            dataSource,
                            writeConnection -> mutationExecutor.delete(writeConnection, table, plan));
                        MutationWriteResult mutationResult = outcome.value();
                        affectedRows = mutationResult.affectedRows();
                        affectedRowsReliable = mutationResult.affectedRowsReliable();
                        transactional = outcome.transactional();
                        yield new OperationResults.MutationResult(
                            "DELETE",
                            table.table(),
                            affectedRows,
                            affectedRowsReliable,
                            transactional);
                    }
                };
                DataExecutionControl.ensureActiveIfCurrent();
                return result;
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
                returnedRows,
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

    private static String logStatus(ApiException failure) {
        if (failure == null) {
            return "SUCCESS";
        }
        return "TARGET_RESULT_UNCERTAIN".equals(failure.getCode()) ? "UNCERTAIN" : "FAILED";
    }

    private void recordLog(
        DataTaskContext context,
        AuthenticatedApiToken token,
        String requestId,
        String operation,
        String tableName,
        Integer inputRows,
        Integer returnedRows,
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
                logStatus(failure),
                inputRows,
                returnedRows,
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
