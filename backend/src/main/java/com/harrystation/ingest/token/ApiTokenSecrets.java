package com.harrystation.ingest.token;

import com.harrystation.ingest.common.TokenUtil;
import org.springframework.stereotype.Component;

/** Shared token secret generation/hash for both ADMIN and USER-owned tokens. */
@Component
public class ApiTokenSecrets {

    public String newRawToken() {
        return "igt_" + TokenUtil.randomToken(32);
    }

    public String tokenPrefix(String rawToken) {
        return rawToken.substring(0, Math.min(12, rawToken.length()));
    }

    public String hash(String rawToken) {
        return TokenUtil.sha256Hex(rawToken);
    }
}
