package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.dto.ApiDataResponse;
import com.harrystation.ingest.data.dto.OperationResults;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class ResponseSizeGuard {

    private final ObjectMapper objectMapper;
    private final SystemConfigService configService;

    public ResponseSizeGuard(ObjectMapper objectMapper, SystemConfigService configService) {
        this.objectMapper = objectMapper;
        this.configService = configService;
    }

    public int maxSelectResponseBytes() {
        int configured = configService.getInt(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, 5_242_880);
        return configured > 0 ? configured : 5_242_880;
    }

    public int rowBytes(Map<String, Object> row) {
        try {
            return objectMapper.writeValueAsBytes(row).length;
        } catch (Exception ex) {
            throw new ApiException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "查询结果无法序列化");
        }
    }

    public void ensureSelectResponse(
        String traceId,
        String requestId,
        OperationResults.SelectResult result
    ) {
        try {
            byte[] body = objectMapper.writeValueAsBytes(
                new ApiDataResponse<>("OK", "ok", traceId, requestId, result));
            if (body.length > maxSelectResponseBytes()) {
                throw responseTooLarge();
            }
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "查询结果无法序列化");
        }
    }

    private static ApiException responseTooLarge() {
        return new ApiException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "RESPONSE_TOO_LARGE",
            "查询响应超过大小上限");
    }
}
