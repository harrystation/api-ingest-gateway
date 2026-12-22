package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.SystemConfigService;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class BoundedJsonTests {

    private final ObjectMapper mapper = JsonMapper.builder().build();

    @Test
    void jsonStringByteCountMatchesJacksonEscaping() throws Exception {
        List<String> values = List.of(
            "",
            "abc",
            "中文",
            "quote\"slash\\",
            "line\nbreak\t",
            "\u0000\u0001",
            "😀",
            "a\u2028b",
            "a/b");
        for (String value : values) {
            long expected = mapper.writeValueAsBytes(value).length;
            assertEquals(expected, JsonStringBytes.quotedBytes(value), value);
        }
    }

    @Test
    void boundedTextReaderStopsBeforeLargeInputEndsAndCloses() {
        String input = "a".repeat(100_000);
        CountingReader reader = new CountingReader(input);
        ResponseBudget budget = new ResponseBudget(100);

        ApiException exception = assertThrows(
            ApiException.class,
            () -> BoundedJsonTextReader.read(reader, budget));

        assertEquals("RESPONSE_TOO_LARGE", exception.getCode());
        assertTrue(reader.charsRead < input.length());
        assertTrue(reader.closed);
    }

    @Test
    void boundedTextReaderCountsChineseAndEscapedBytesExactly() throws Exception {
        String value = "中文\"\\\n\u0001😀";
        long quotedBytes = JsonStringBytes.quotedBytes(value);
        assertEquals(mapper.writeValueAsBytes(value).length, quotedBytes);

        ResponseBudget exact = new ResponseBudget(quotedBytes);
        assertEquals(value, BoundedJsonTextReader.read(new StringReader(value), exact));
        assertEquals(0, exact.remaining());

        assertThrows(
            ApiException.class,
            () -> BoundedJsonTextReader.read(
                new StringReader(value),
                new ResponseBudget(quotedBytes - 1)));
    }

    @Test
    void responseSizeGuardCountsJsonBytesExactlyWithinLimit() {
        ResponseSizeGuard guard = new ResponseSizeGuard(mapper, org.mockito.Mockito.mock(SystemConfigService.class));
        String value = "中文\"\\\n\u0001😀";
        long expected = mapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8).length;

        assertEquals(expected, guard.countJsonBytes(value, expected));
        ApiException exception = assertThrows(
            ApiException.class,
            () -> guard.countJsonBytes(value, expected - 1));
        assertEquals("RESPONSE_TOO_LARGE", exception.getCode());
    }

    private static final class CountingReader extends Reader {

        private final StringReader delegate;
        private int charsRead;
        private boolean closed;

        private CountingReader(String value) {
            this.delegate = new StringReader(value);
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            int read = delegate.read(buffer, offset, length);
            if (read > 0) {
                charsRead += read;
            }
            return read;
        }

        @Override
        public void close() {
            closed = true;
            delegate.close();
        }
    }
}
