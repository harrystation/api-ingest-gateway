package com.harrystation.ingest.token;

public record ApiTokenSecretResponse(
    String token,
    ApiTokenResponse tokenInfo
) {
}
