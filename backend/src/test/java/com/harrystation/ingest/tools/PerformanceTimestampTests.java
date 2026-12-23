package com.harrystation.ingest.tools;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.junit.jupiter.api.Test;

class PerformanceTimestampTests {
    @Test void isoAndLegacyPowerShellUtcTimestampIdentifySameInstant() {
        Instant expected = Instant.parse("2026-12-22T10:36:30Z");
        assertEquals(expected, Step8PerfTarget.parseSince("2026-12-22T10:36:30Z"));
        assertEquals(expected, Step8PerfTarget.parseSince("12/22/2026 10:36:30"));
    }
    @Test void invalidTimestampIsRejected() {
        assertThrows(DateTimeParseException.class, () -> Step8PerfTarget.parseSince("12/32/2026 10:36:30"));
        assertThrows(DateTimeParseException.class, () -> Step8PerfTarget.parseSince("yesterday"));
    }
}
