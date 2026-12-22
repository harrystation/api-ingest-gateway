package com.harrystation.ingest.data;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.sql.ResultSet;
import java.sql.SQLException;
import tools.jackson.core.io.JsonStringEncoder;

/**
 * Reads a text column through a character stream, counting JSON-escaped UTF-8
 * bytes as it goes. It never calls getString() and stops as soon as the current
 * response budget cannot fit the next chunk.
 */
final class BoundedJsonTextReader {

    private static final int CHUNK_CHARS = 1024;

    private BoundedJsonTextReader() {
    }

    static String read(ResultSet result, int index, ResponseBudget budget) throws SQLException {
        try {
            return read(result.getCharacterStream(index), budget);
        } catch (IOException ex) {
            throw new SQLException("读取文本列失败", ex);
        }
    }

    static String read(Reader reader, ResponseBudget budget) throws IOException {
        if (reader == null) {
            budget.consume(4);
            return null;
        }
        try (Reader source = new BufferedReader(reader, 8192)) {
            budget.consume(2);
            StringBuilder result = new StringBuilder();
            StringBuilder chunk = new StringBuilder(CHUNK_CHARS + 1);
            StringBuilder escaped = new StringBuilder(CHUNK_CHARS * 2);
            JsonStringEncoder encoder = JsonStringEncoder.getInstance();
            int value;
            while ((value = source.read()) != -1) {
                char ch = (char) value;
                chunk.append(ch);
                if (Character.isHighSurrogate(ch)) {
                    int low = source.read();
                    if (low != -1) {
                        chunk.append((char) low);
                    }
                }
                if (chunk.length() >= CHUNK_CHARS) {
                    appendChunk(encoder, chunk, escaped, result, budget);
                }
            }
            if (chunk.length() > 0) {
                appendChunk(encoder, chunk, escaped, result, budget);
            }
            return result.toString();
        }
    }

    private static void appendChunk(
        JsonStringEncoder encoder,
        StringBuilder chunk,
        StringBuilder escaped,
        StringBuilder result,
        ResponseBudget budget
    ) {
        escaped.setLength(0);
        encoder.quoteAsString(chunk, escaped);
        budget.consume(JsonStringBytes.escapedUtf8Bytes(escaped));
        result.append(chunk);
        chunk.setLength(0);
    }
}
