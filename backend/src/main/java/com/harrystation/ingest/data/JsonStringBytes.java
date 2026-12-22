package com.harrystation.ingest.data;

import tools.jackson.core.io.JsonStringEncoder;

/**
 * Counts the UTF-8 bytes Jackson emits for JSON string values without building
 * a complete serialized byte array. Text columns are processed in chunks by
 * {@link BoundedJsonTextReader}.
 */
final class JsonStringBytes {

    private JsonStringBytes() {
    }

    static long quotedBytes(CharSequence value) {
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        JsonStringEncoder.getInstance().quoteAsString(value, escaped);
        return 2 + escapedUtf8Bytes(escaped);
    }

    static long escapedUtf8Bytes(CharSequence escaped) {
        long bytes = 0;
        int length = escaped.length();
        for (int i = 0; i < length; i++) {
            char ch = escaped.charAt(i);
            if (ch < 0x80) {
                bytes += 1;
            } else if (ch < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(ch) && i + 1 < length
                && Character.isLowSurrogate(escaped.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }
}
