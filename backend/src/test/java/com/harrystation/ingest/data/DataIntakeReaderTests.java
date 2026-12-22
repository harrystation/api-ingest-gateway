package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.io.ByteArrayInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class DataIntakeReaderTests {

    @Test
    void readsBodyWithinBound() throws Exception {
        byte[] body = {1, 2, 3, 4};
        assertArrayEquals(
            body,
            DataIntakeReader.read(new ByteArrayInputStream(body), 4));
    }

    @Test
    void rejectsBodyBeyondBound() {
        ApiException exception = assertThrows(
            ApiException.class,
            () -> DataIntakeReader.read(new ByteArrayInputStream(new byte[5]), 4));
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatus());
    }

    @Test
    void declaredContentLengthIsRejectedBeforeRead() {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(eq(ConfigKeys.DATA_MAX_JSON_BYTES), anyInt())).thenReturn(4);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContent(new byte[5]);

        ApiException exception = assertThrows(
            ApiException.class,
            () -> new DataIntakeReader(config).read(request));
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatus());
    }
}
