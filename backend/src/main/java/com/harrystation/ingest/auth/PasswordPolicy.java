package com.harrystation.ingest.auth;

import com.harrystation.ingest.common.ApiException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;

/** BCrypt consumes at most 72 UTF-8 bytes; reject, never truncate user input. */
public final class PasswordPolicy {
    private PasswordPolicy() { }
    public static boolean exceedsByteLimit(String password) {
        return password != null && (password.length() > 128
            || password.getBytes(StandardCharsets.UTF_8).length > 72);
    }
    public static String requireValid(String password) {
        if (password == null || password.length() < 8 || exceedsByteLimit(password)) {
            throw new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_ERROR",
                "密码至少8个字符，且UTF-8编码不得超过72字节");
        }
        return password;
    }
}
