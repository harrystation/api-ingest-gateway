package com.harrystation.ingest.ingest;

import com.harrystation.ingest.apikey.ApiKeyRecord;
import com.harrystation.ingest.apikey.ApiKeyService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.log.IngestLogRepository;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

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

    public IngestService(
        ApiKeyService apiKeyService,
        DataSourceRepository dataSourceRepository,
        DataSourceRegistry dataSourceRegistry,
        JdbcInsertWriter insertWriter,
        IngestLogRepository logRepository
    ) {
        this.apiKeyService = apiKeyService;
        this.dataSourceRepository = dataSourceRepository;
        this.dataSourceRegistry = dataSourceRegistry;
        this.insertWriter = insertWriter;
        this.logRepository = logRepository;
    }

    public InsertResponse insert(String rawApiKey, InsertRequest request) {
        ApiKeyRecord apiKey = apiKeyService.authenticate(rawApiKey);
        long startedAt = System.nanoTime();
        String requestId = request.requestId() == null || request.requestId().isBlank()
            ? UUID.randomUUID().toString()
            : request.requestId().trim();
        String tableName = request.table() == null ? null : request.table().trim();
        int rowCount = 0;

        try {
            if (requestId.length() > MAX_REQUEST_ID_LENGTH) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "requestId 不能超过 128 个字符");
            }
            String allowedTable = apiKeyService.resolveAllowedTable(apiKey, request.table());
            tableName = allowedTable;
            DataSourceRecord dataSource = dataSourceRepository.findById(apiKey.dataSourceId())
                .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "API Key 绑定的数据源不存在"));
            if (!dataSource.enabled()) {
                throw new ApiException(HttpStatus.FORBIDDEN, "数据源已停用");
            }

            List<Map<String, JsonNode>> rows = insertWriter.parseRows(request.insertData());
            rowCount = rows.size();
            int affectedRows;
            try (Connection connection = dataSourceRegistry.getConnection(apiKey.dataSourceId())) {
                connection.setAutoCommit(false);
                try {
                    JdbcInsertWriter.WriteResult result = insertWriter.write(
                        connection, dataSource.dbType(), allowedTable, rows);
                    connection.commit();
                    affectedRows = result.affectedRows();
                } catch (Exception ex) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackEx) {
                        ex.addSuppressed(rollbackEx);
                    }
                    throw ex;
                }
            }

            recordLog(apiKey, tableName, requestId, rowCount, affectedRows, "SUCCESS", null, startedAt);
            return new InsertResponse(0, "ok", requestId, tableName, rowCount, affectedRows);
        } catch (ApiException ex) {
            recordLog(apiKey, tableName, requestId, rowCount, 0, "FAILED", ex.getMessage(), startedAt);
            throw ex;
        } catch (Exception ex) {
            log.warn("插入数据失败，apiKeyId={}, table={}", apiKey.id(), tableName, ex);
            recordLog(apiKey, tableName, requestId, rowCount, 0, "FAILED",
                ex.getClass().getSimpleName() + ": " + ex.getMessage(), startedAt);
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

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
