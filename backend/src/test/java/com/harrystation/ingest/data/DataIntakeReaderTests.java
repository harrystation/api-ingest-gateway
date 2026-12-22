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
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class DataIntakeReaderTests {

    @Test
    void readsBodyWithinBound() throws Exception {
        byte[] body = {1, 2, 3, 4};
        Context context = context(1024);
        DataBodyReservation reservation = context.budget().beginIntake();
        try {
            assertArrayEquals(
                body,
                DataIntakeReader.read(new ByteArrayInputStream(body), 4, reservation));
            assertEquals(4, context.budget().intakeBytes());
        } finally {
            reservation.release();
        }
        assertEquals(0, context.budget().intakeBytes());
    }

    @Test
    void rejectsBodyBeyondBound() {
        Context context = context(1024);
        DataBodyReservation reservation = context.budget().beginIntake();
        try {
            ApiException exception = assertThrows(
                ApiException.class,
                () -> DataIntakeReader.read(new ByteArrayInputStream(new byte[5]), 4, reservation));
            assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatus());
        } finally {
            reservation.release();
        }
    }

    @Test
    void declaredContentLengthIsRejectedBeforeRead() {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(eq(ConfigKeys.DATA_MAX_JSON_BYTES), anyInt())).thenReturn(4);
        DataPlaneMetrics metrics = new DataPlaneMetrics();
        DataSchedulingSettings settings = new DataSchedulingSettings(config, 10, 1024, 1024, 50_000, 30_000L);
        DataBodyBudget budget = new DataBodyBudget(settings, metrics, 1024, 1024);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContent(new byte[5]);
        DataBodyReservation reservation = budget.beginIntake();

        ApiException exception = assertThrows(
            ApiException.class,
            () -> new DataIntakeReader(config, metrics).read(request, reservation));
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatus());
        reservation.release();
    }

    @Test
    void intakeMemoryLimitRejectsActualBytes() {
        Context context = context(3);
        DataBodyReservation reservation = context.budget().beginIntake();
        try {
            ApiException exception = assertThrows(
                ApiException.class,
                () -> DataIntakeReader.read(
                    new ByteArrayInputStream(new byte[5]),
                    100,
                    reservation));
            assertEquals("DATA_INTAKE_MEMORY_LIMIT", exception.getCode());
            assertEquals(HttpStatus.TOO_MANY_REQUESTS, exception.getStatus());
        } finally {
            reservation.release();
        }
        assertEquals(0, context.budget().intakeBytes());
    }

    @Test
    void unknownContentLengthIsBoundedByActualChunkedBytes() throws Exception {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(eq(ConfigKeys.DATA_MAX_JSON_BYTES), anyInt())).thenReturn(100);
        DataPlaneMetrics metrics = new DataPlaneMetrics();
        DataSchedulingSettings settings = new DataSchedulingSettings(config, 10, 1024, 1024, 50_000, 30_000L);
        DataBodyBudget budget = new DataBodyBudget(settings, metrics, 1024, 1024);
        HttpServletRequest request = mock(HttpServletRequest.class);
        byte[] body = "chunked-body".getBytes(StandardCharsets.UTF_8);
        when(request.getContentLengthLong()).thenReturn(-1L);
        when(request.getInputStream()).thenReturn(new ChunkedInputStream(body, 2));
        DataBodyReservation reservation = budget.beginIntake();
        try {
            assertArrayEquals(
                body,
                new DataIntakeReader(config, metrics).read(request, reservation));
            assertEquals(body.length, budget.intakeBytes());
        } finally {
            reservation.release();
        }
        assertEquals(0, budget.intakeBytes());
    }

    @Test
    void unknownContentLengthStillRejectsTooLargeBody() throws Exception {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(eq(ConfigKeys.DATA_MAX_JSON_BYTES), anyInt())).thenReturn(4);
        DataPlaneMetrics metrics = new DataPlaneMetrics();
        DataSchedulingSettings settings = new DataSchedulingSettings(config, 10, 1024, 1024, 50_000, 30_000L);
        DataBodyBudget budget = new DataBodyBudget(settings, metrics, 1024, 1024);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getContentLengthLong()).thenReturn(-1L);
        when(request.getInputStream()).thenReturn(new ChunkedInputStream(new byte[5], 2));
        DataBodyReservation reservation = budget.beginIntake();
        try {
            ApiException exception = assertThrows(
                ApiException.class,
                () -> new DataIntakeReader(config, metrics).read(request, reservation));
            assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatus());
        } finally {
            reservation.release();
        }
        assertEquals(0, budget.intakeBytes());
    }

    @Test
    void readFailureCanReleaseReservationExactlyOnce() throws Exception {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(eq(ConfigKeys.DATA_MAX_JSON_BYTES), anyInt())).thenReturn(100);
        DataPlaneMetrics metrics = new DataPlaneMetrics();
        DataSchedulingSettings settings = new DataSchedulingSettings(config, 10, 1024, 1024, 50_000, 30_000L);
        DataBodyBudget budget = new DataBodyBudget(settings, metrics, 1024, 1024);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getContentLengthLong()).thenReturn(-1L);
        when(request.getInputStream()).thenAnswer(
            invocation -> new FailingInputStream(new byte[] {1, 2, 3}));
        DataBodyReservation reservation = budget.beginIntake();
        try {
            ApiException exception = assertThrows(
                ApiException.class,
                () -> new DataIntakeReader(config, metrics).read(request, reservation));
            assertEquals("VALIDATION_ERROR", exception.getCode());
        } finally {
            reservation.release();
            reservation.release();
        }
        assertEquals(0, budget.intakeBytes());
    }

    private static Context context(long intakeLimit) {
        SystemConfigService config = mock(SystemConfigService.class);
        DataPlaneMetrics metrics = new DataPlaneMetrics();
        DataSchedulingSettings settings = new DataSchedulingSettings(
            config, 10, 1024, intakeLimit, 50_000, 30_000L);
        DataBodyBudget budget = new DataBodyBudget(settings, metrics, intakeLimit, 1024);
        return new Context(metrics, budget);
    }

    private record Context(DataPlaneMetrics metrics, DataBodyBudget budget) {
    }

    private static final class ChunkedInputStream extends ServletInputStream {

        private final byte[] data;
        private final int chunkSize;
        private int position;

        private ChunkedInputStream(byte[] data, int chunkSize) {
            this.data = data;
            this.chunkSize = chunkSize;
        }

        @Override
        public int read() {
            return position < data.length ? data[position++] & 0xff : -1;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (position >= data.length) {
                return -1;
            }
            int count = Math.min(Math.min(length, chunkSize), data.length - position);
            System.arraycopy(data, position, buffer, offset, count);
            position += count;
            return count;
        }

        @Override
        public boolean isFinished() {
            return position >= data.length;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FailingInputStream extends ServletInputStream {

        private final byte[] data;
        private int position;

        private FailingInputStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() throws IOException {
            if (position < data.length) {
                return data[position++] & 0xff;
            }
            throw new IOException("client disconnected");
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (position < data.length) {
                int count = Math.min(length, data.length - position);
                System.arraycopy(data, position, buffer, offset, count);
                position += count;
                return count;
            }
            throw new IOException("client disconnected");
        }

        @Override
        public boolean isFinished() {
            return false;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException();
        }
    }
}
