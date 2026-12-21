package com.harrystation.ingest.auth;

import com.harrystation.ingest.common.ApiException;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.text.ParseException;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    public record Claims(long userId, String username, String role, int tokenVersion) {
    }

    private final MACSigner signer;
    private final MACVerifier verifier;

    public JwtService(@Value("${app.security.jwt-secret}") String secretBase64) {
        byte[] secret;
        try {
            secret = Base64.getDecoder().decode(secretBase64.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("app.security.jwt-secret must be valid Base64", ex);
        }
        if (secret.length < 32) {
            throw new IllegalStateException("app.security.jwt-secret must decode to at least 32 bytes");
        }
        try {
            this.signer = new MACSigner(secret);
            this.verifier = new MACVerifier(secret);
        } catch (JOSEException ex) {
            throw new IllegalStateException("无法初始化 JWT 签名器", ex);
        }
    }

    public String issueAccessToken(UserRecord user, int ttlMinutes) {
        Instant now = Instant.now();
        Date expiration = Date.from(now.plusSeconds(ttlMinutes * 60L));
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .subject(Long.toString(user.id()))
            .claim("username", user.username())
            .claim("role", user.role())
            .claim("tv", user.tokenVersion())
            .claim("token_use", "access")
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(now))
            .expirationTime(expiration)
            .build();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException ex) {
            throw new IllegalStateException("JWT 签发失败", ex);
        }
    }

    public Claims parseAccessToken(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!jwt.verify(verifier)) {
                throw unauthorized();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (!"access".equals(claims.getStringClaim("token_use"))) {
                throw unauthorized();
            }
            Date expiration = claims.getExpirationTime();
            if (expiration == null || expiration.before(new Date())) {
                throw unauthorized();
            }
            long userId;
            try {
                userId = Long.parseLong(claims.getSubject());
            } catch (NumberFormatException ex) {
                throw unauthorized();
            }
            Object tvClaim = claims.getClaim("tv");
            int tokenVersion = tvClaim instanceof Number number ? number.intValue() : 0;
            return new Claims(
                userId,
                claims.getStringClaim("username"),
                claims.getStringClaim("role"),
                tokenVersion);
        } catch (ParseException | JOSEException ex) {
            throw unauthorized();
        }
    }

    private static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "登录已失效，请重新登录");
    }
}
