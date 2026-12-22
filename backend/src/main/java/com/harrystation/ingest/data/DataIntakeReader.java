package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Reads the raw request body on the intake thread. Bytes are charged to the
 * caller's reservation as they are actually read; Content-Length is only an
 * early rejection hint and is never trusted as the final byte count.
 */
@Component
public class DataIntakeReader {

    private static final long DEFAULT_MAX_BODY_BYTES = 5_242_880L;
    private static final long HARD_MAX_BODY_BYTES = 5_242_880L;

    private final SystemConfigService configService;
    private final DataPlaneMetrics metrics;

    public DataIntakeReader(SystemConfigService configService, DataPlaneMetrics metrics) {
        this.configService = configService;
        this.metrics = metrics;
    }

    public byte[] read(HttpServletRequest request, DataBodyReservation reservation) {
        long maxBytes = maxBodyBytes();
        long declared = request.getContentLengthLong();
        if (declared > maxBytes) {
            metrics.payloadTooLarge();
            throw tooLarge();
        }
        try {
            return read(request.getInputStream(), maxBytes, reservation);
        } catch (ApiException ex) {
            if ("PAYLOAD_TOO_LARGE".equals(ex.getCode())) {
                metrics.payloadTooLarge();
            }
            throw ex;
        } catch (IOException ex) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "读取请求体失败");
        }
    }

    public static byte[] read(
        InputStream input,
        long maxBytes,
        DataBodyReservation reservation
    ) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw tooLarge();
            }
            reservation.addIntake(read);
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private long maxBodyBytes() {
        long configured = configService.getInt(ConfigKeys.DATA_MAX_JSON_BYTES, 5_242_880);
        if (configured <= 0) {
            return DEFAULT_MAX_BODY_BYTES;
        }
        return Math.min(configured, HARD_MAX_BODY_BYTES);
    }

    private static ApiException tooLarge() {
        return new ApiException(
            HttpStatus.PAYLOAD_TOO_LARGE,
            "PAYLOAD_TOO_LARGE",
            "请求体超过大小上限");
    }
}
