package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import org.springframework.http.HttpStatus;

/**
 * A bounded byte counter. Every read or serialization step reserves its exact
 * JSON byte cost before producing more retained data.
 */
final class ResponseBudget {

    private long remaining;

    ResponseBudget(long limit) {
        this.remaining = Math.max(0L, limit);
    }

    long remaining() {
        return remaining;
    }

    void consume(long bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("byte count must not be negative");
        }
        if (bytes > remaining) {
            throw responseTooLarge();
        }
        remaining -= bytes;
    }

    static ApiException responseTooLarge() {
        return new ApiException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "RESPONSE_TOO_LARGE",
            "查询响应超过大小上限");
    }
}
