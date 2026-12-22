package com.harrystation.ingest.token;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TokenUtil;
import com.harrystation.ingest.input.InputPluginRegistry;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Reusable machine-token authentication for the Step 4 data API. It never
 * accepts an administrator access JWT: machine tokens are random opaque values
 * looked up by SHA-256 hash.
 */
@Service
public class ApiTokenAuthenticator {

    private static final int MAX_RAW_TOKEN_LENGTH = 512;

    private final ApiTokenRepository repository;
    private final ApiTokenCodec codec;
    private final InputPluginRegistry pluginRegistry;
    private final Clock clock;

    public ApiTokenAuthenticator(
        ApiTokenRepository repository,
        ApiTokenCodec codec,
        InputPluginRegistry pluginRegistry,
        Clock clock
    ) {
        this.repository = repository;
        this.codec = codec;
        this.pluginRegistry = pluginRegistry;
        this.clock = clock;
    }

    public AuthenticatedApiToken authenticate(String rawToken) {
        if (rawToken == null) {
            throw unauthorized();
        }
        String token = rawToken.trim();
        if (token.isEmpty() || token.length() > MAX_RAW_TOKEN_LENGTH) {
            throw unauthorized();
        }
        ApiTokenRecord record = repository.findByTokenHash(TokenUtil.sha256Hex(token))
            .orElseThrow(ApiTokenAuthenticator::unauthorized);
        return toAuthenticated(record);
    }

    /**
     * Re-reads the same token row after queue admission so revoke, expiry,
     * disable and allow-list changes are applied to queued work.
     */
    public AuthenticatedApiToken authenticateById(long tokenId) {
        ApiTokenRecord record = repository.findById(tokenId)
            .orElseThrow(ApiTokenAuthenticator::unauthorized);
        return toAuthenticated(record);
    }

    private AuthenticatedApiToken toAuthenticated(ApiTokenRecord record) {
        if (!record.activeAt(clock.instant())) {
            throw unauthorized();
        }
        try {
            pluginRegistry.require(record.inputPluginCode());
            return new AuthenticatedApiToken(
                record,
                codec.readTables(record.allowedTablesJson()),
                codec.readOperations(record.allowedOperationsJson()),
                pluginRegistry.require(record.inputPluginCode()).descriptor());
        } catch (ApiException ex) {
            throw unauthorized();
        }
    }

    private static ApiException unauthorized() {
        return new ApiException(
            HttpStatus.UNAUTHORIZED,
            "UNAUTHENTICATED",
            "机器 Token 无效、已过期或已撤销");
    }
}
