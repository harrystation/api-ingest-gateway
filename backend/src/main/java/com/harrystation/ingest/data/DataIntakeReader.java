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
 * Reads the raw request body on the intake thread, bounded by actual bytes
 * received. Full JSON parsing remains in the data worker thread.
 */
@Component
public class DataIntakeReader {

    private final SystemConfigService configService;

    public DataIntakeReader(SystemConfigService configService) {
        this.configService = configService;
    }

    public byte[] read(HttpServletRequest request) {
        long maxBytes = configService.getInt(ConfigKeys.DATA_MAX_JSON_BYTES, 5_242_880);
        if (maxBytes < 0) {
            maxBytes = 5_242_880;
        }
        long declared = request.getContentLengthLong();
        if (declared > maxBytes) {
            throw tooLarge();
        }
        try {
            return read(request.getInputStream(), maxBytes);
        } catch (IOException ex) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "读取请求体失败");
        }
    }

    public static byte[] read(InputStream input, long maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw tooLarge();
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static ApiException tooLarge() {
        return new ApiException(
            HttpStatus.PAYLOAD_TOO_LARGE,
            "PAYLOAD_TOO_LARGE",
            "请求体超过大小上限");
    }
}
