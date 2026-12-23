package com.harrystation.ingest.ingest;

import com.harrystation.ingest.apikey.ApiKeyRecord;
import com.harrystation.ingest.apikey.ApiKeyService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.data.DataExecutionControl;
import com.harrystation.ingest.data.DataWriteTransaction;
import com.harrystation.ingest.data.PhysicalTableResolver;
import com.harrystation.ingest.data.ResolvedTable;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.log.IngestLogRepository;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);
    private static final int MAX_REQUEST_ID_LENGTH = 128;
    private static final int MAX_TABLE_NAME_LENGTH = 255;
    private static final int MAX_ERROR_MESSAGE_LENGTH = 1000;

    private final ApiKeyService apiKeyService;
    private final DataSourceRepository dataSourceRepository;
    private final DataSourceRegistry dataSourceRegistry;
    private final JdbcInsertWriter insertWriter;
    private final IngestLogRepository logRepository;
    private final PhysicalTableResolver physicalTableResolver;
    private final DataWriteTransaction writeTransaction;
    private final ObjectMapper objectMapper;

    public IngestService(
        ApiKeyService apiKeyService,
        DataSourceRepository dataSourceRepository,
        DataSourceRegistry dataSourceRegistry,
        JdbcInsertWriter insertWriter,
        IngestLogRepository logRepository,
        PhysicalTableResolver physicalTableResolver,
        DataWriteTransaction writeTransaction,
        ObjectMapper objectMapper
    ) {
        this.apiKeyService = apiKeyService;
        this.dataSourceRepository = dataSourceRepository;
        this.dataSourceRegistry = dataSourceRegistry;
        this.insertWriter = insertWriter;
        this.logRepository = logRepository;
        this.physicalTableResolver = physicalTableResolver;
        this.writeTransaction = writeTransaction;
        this.objectMapper = objectMapper;
    }

    public InsertResponse process(long apiKeyId, long expectedDataSourceId, byte[] rawBody) {
        ApiKeyRecord apiKey = apiKeyService.authenticateById(apiKeyId);
        if (apiKey.dataSourceId() != expectedDataSourceId) {
            throw new ApiException(HttpStatus.CONFLICT, "API Key 绑定数据源已变化，请重新发起请求");
        }
        long startedAt = System.nanoTime();
        String requestId = null;
        String tableName = null;
        int rowCount = 0;

        try {
            DataExecutionControl.ensureActiveIfCurrent();
            InsertRequest request;
            try {
                request = objectMapper.readValue(rawBody, InsertRequest.class);
            } catch (JacksonException ex) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "请求体不是合法的 JSON");
            }
            if (request.table() == null || request.table().isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "table 不能为空");
            }
            if (request.insertData() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 不能为空");
            }
            requestId = request.requestId() == null || request.requestId().isBlank()
                ? UUID.randomUUID().toString()
                : request.requestId().trim();
            if (requestId.length() > MAX_REQUEST_ID_LENGTH) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "requestId 不能超过 128 个字符");
            }
            tableName = request.table().trim();
            DataSourceRecord dataSource = dataSourceRepository.findById(apiKey.dataSourceId())
                .orElseThrow(() -> new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "API Key 绑定的数据源不存在"));
            if (!dataSource.enabled()) {
                throw new ApiException(HttpStatus.FORBIDDEN, "数据源已停用");
            }
            if (!dataSource.allowedOperations().contains(DataOperation.INSERT)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "数据源当前未允许 INSERT");
            }

            List<Map<String, JsonNode>> rows = insertWriter.parseRows(request.insertData());
            rowCount = rows.size();
            List<TableIdentity> allowed = apiKeyService.allowedTables(apiKey).stream()
                .map(table -> new TableIdentity(null, null, table))
                .toList();
            Connection connection = null;
            try {
                try {
                    connection = dataSourceRegistry.getConnection(apiKey.dataSourceId());
                } catch (SQLException ex) {
                    throw JdbcErrors.dataConnectionFailed(ex);
                }
                DataExecutionControl.registerConnectionIfCurrent(connection);
                DataExecutionControl.ensureActiveIfCurrent();
                ResolvedTable table = physicalTableResolver.resolveAuthorized(
                    connection,
                    dataSource,
                    allowed,
                    new TableIdentity(null, null, request.table()),
                    "API Key 无权写入表: " + request.table(),
                    true);
                com.harrystation.ingest.data.TableTransactionSupport.require(connection, dataSource, table);
                DataExecutionControl.ensureActiveIfCurrent();
                tableName = table.table();
                DataWriteTransaction.WriteOutcome<JdbcInsertWriter.WriteResult> outcome = writeTransaction.execute(
                    connection,
                    dataSource,
                    rowCount,
                    writeConnection -> insertWriter.writeResolved(writeConnection, table, rows));
                JdbcInsertWriter.WriteResult result = outcome.value();
                DataExecutionControl.ensureActiveIfCurrent();
                recordLog(
                    apiKey,
                    tableName,
                    requestId,
                    rowCount,
                    result.affectedRows(),
                    "SUCCESS",
                    null,
                    startedAt);
                return new InsertResponse(
                    0,
                    "ok",
                    requestId,
                    tableName,
                    rowCount,
                    result.affectedRows());
            } finally {
                closeQuietly(connection);
            }
        } catch (ApiException ex) {
            recordLog(apiKey, tableName, requestId, rowCount, 0, "FAILED", ex.getMessage(), startedAt);
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("插入数据失败，apiKeyId={}, table={}", apiKey.id(), tableName, ex);
            recordLog(apiKey, tableName, requestId, rowCount, 0, "FAILED", "写入失败", startedAt);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "写入失败");
        }
    }

    private void recordLog(
        ApiKeyRecord apiKey,
        String tableName,
        String requestId,
        int rowCount,
        int affectedRows,
        String status,
        String errorMessage,
        long startedAt
    ) {
        try {
            long durationMs = (System.nanoTime() - startedAt) / 1_000_000L;
            logRepository.insert(
                apiKey.id(),
                apiKey.dataSourceId(),
                truncate(tableName, MAX_TABLE_NAME_LENGTH),
                truncate(requestId, MAX_REQUEST_ID_LENGTH),
                rowCount,
                affectedRows,
                status,
                truncate(errorMessage, MAX_ERROR_MESSAGE_LENGTH),
                durationMs);
        } catch (Exception ex) {
            log.warn("写入调用日志失败，apiKeyId={}", apiKey.id(), ex);
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException ex) {
            log.warn("释放目标连接失败", ex);
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
