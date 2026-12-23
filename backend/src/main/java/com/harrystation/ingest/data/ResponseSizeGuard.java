package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.dto.ApiDataResponse;
import com.harrystation.ingest.data.dto.OperationResults;
import java.io.IOException;
import java.io.OutputStream;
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

    /**
     * Serializes to a counting sink instead of allocating a complete byte array.
     * The sink throws as soon as the configured limit would be crossed.
     */
    long countJsonBytes(Object value, long limit) {
        BoundedCountingOutputStream output = new BoundedCountingOutputStream(limit);
        try {
            objectMapper.writeValue(output, value);
            return output.count();
        } catch (Exception ex) {
            if (containsLimitExceeded(ex)) {
                throw ResponseBudget.responseTooLarge();
            }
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
        countJsonBytes(
            new ApiDataResponse<>("OK", "ok", traceId, requestId, result),
            maxSelectResponseBytes());
    }

    public void ensureTableInfoResponse(
        String traceId,
        String requestId,
        TableInfoResult result
    ) {
        countJsonBytes(
            new ApiDataResponse<>("OK", "ok", traceId, requestId, result),
            maxSelectResponseBytes());
    }

    private static boolean containsLimitExceeded(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof ResponseLimitExceeded) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static final class ResponseLimitExceeded extends RuntimeException {
    }

    private static final class BoundedCountingOutputStream extends OutputStream {

        private long count;
        private final long limit;

        private BoundedCountingOutputStream(long limit) {
            this.limit = Math.max(0L, limit);
        }

        @Override
        public void write(int value) throws IOException {
            if (count >= limit) {
                throw new ResponseLimitExceeded();
            }
            count++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if (length > limit - count) {
                throw new ResponseLimitExceeded();
            }
            count += length;
        }

        private long count() {
            return count;
        }
    }
}
