package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.ingest.LegacyIngestExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class LegacyIngestExceptionHandlerTests {

    @Test
    void passesRetryAfterHeaderThrough() {
        LegacyIngestExceptionHandler handler = new LegacyIngestExceptionHandler();
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        ApiException exception = new ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "RATE_LIMITED",
            "data queue is full",
            null,
            null,
            7,
            null);

        var result = handler.handleApi(
            exception,
            new MockHttpServletRequest(),
            servletResponse);

        assertEquals(429, result.getStatusCode().value());
        assertEquals(429, result.getBody().code());
        assertEquals("data queue is full", result.getBody().message());
        assertEquals("7", servletResponse.getHeader("Retry-After"));
    }
}
