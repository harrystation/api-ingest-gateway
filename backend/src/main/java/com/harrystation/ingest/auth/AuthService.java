package com.harrystation.ingest.auth;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TokenUtil;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    public record LoginResult(
        UserRecord user,
        String accessToken,
        int accessTtlSeconds,
        String refreshToken,
        int refreshTtlSeconds,
        Instant refreshExpiresAt
    ) {
    }

    public record RefreshResult(
        UserRecord user,
        String accessToken,
        int accessTtlSeconds,
        String refreshToken,
        int refreshTtlSeconds,
        Instant refreshExpiresAt
    ) {
    }

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final SystemConfigService configService;

    public AuthService(
        UserRepository userRepository,
        RefreshTokenRepository refreshTokenRepository,
        JwtService jwtService,
        PasswordEncoder passwordEncoder,
        SystemConfigService configService
    ) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.jwtService = jwtService;
        this.passwordEncoder = passwordEncoder;
        this.configService = configService;
    }

    public LoginResult login(String rawUsername, String rawPassword) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (username.isEmpty() || rawPassword == null || rawPassword.isEmpty()) {
            throw invalidCredentials();
        }
        UserRecord user = userRepository.findByUsername(username)
            .orElseThrow(AuthService::invalidCredentials);
        if (!passwordEncoder.matches(rawPassword, user.passwordHash())) {
            throw invalidCredentials();
        }
        if (!user.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "账号已停用");
        }
        return newLoginSession(user, TokenUtil.refreshToken());
    }

    public RefreshResult refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw invalidRefresh();
        }
        RefreshTokenRecord record = refreshTokenRepository
            .findByTokenHash(TokenUtil.sha256Hex(rawRefreshToken.trim()))
            .orElseThrow(AuthService::invalidRefresh);
        if (record.consumedAt() != null) {
            refreshTokenRepository.revokeFamily(record.familyId());
            throw invalidRefresh();
        }
        if (!record.activeAt(Instant.now())) {
            throw invalidRefresh();
        }
        UserRecord user = userRepository.findById(record.userId())
            .orElseThrow(AuthService::invalidRefresh);
        if (!user.enabled()) {
            refreshTokenRepository.revokeFamily(record.familyId());
            throw invalidRefresh();
        }
        if (!refreshTokenRepository.consume(record.id())) {
            refreshTokenRepository.revokeFamily(record.familyId());
            throw invalidRefresh();
        }
        return rotateRefreshToken(user, record.familyId());
    }

    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        refreshTokenRepository.findByTokenHash(TokenUtil.sha256Hex(rawRefreshToken.trim()))
            .ifPresent(record -> refreshTokenRepository.revokeById(record.id()));
    }

    public UserRecord register(String rawUsername, String rawPassword) {
        if (!configService.getBoolean(ConfigKeys.AUTH_REGISTRATION_ENABLED, false)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "REGISTRATION_DISABLED", "注册未开放");
        }
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (!username.matches("[A-Za-z0-9_.-]{3,64}")) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "用户名需为 3-64 位字母、数字、点、下划线或短横线");
        }
        validatePassword(rawPassword);
        if (userRepository.findByUsername(username).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "用户名已存在");
        }
        try {
            long id = userRepository.insert(
                username,
                passwordEncoder.encode(rawPassword),
                "USER",
                true,
                false);
            return userRepository.findById(id)
                .orElseThrow(() -> new IllegalStateException("用户创建后未能读取"));
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "用户名已存在");
        }
    }

    public void changePassword(long userId, String oldPassword, String newPassword) {
        UserRecord user = userRepository.findById(userId)
            .orElseThrow(AuthService::invalidCredentials);
        if (oldPassword == null || !passwordEncoder.matches(oldPassword, user.passwordHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD", "旧密码不正确");
        }
        validatePassword(newPassword);
        if (passwordEncoder.matches(newPassword, user.passwordHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "新密码不能与旧密码相同");
        }
        userRepository.updatePassword(user.id(), passwordEncoder.encode(newPassword), false);
        refreshTokenRepository.revokeAllForUser(user.id());
    }

    public void adminResetPassword(long userId, String newPassword) {
        UserRecord user = userRepository.findById(userId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "用户不存在"));
        validatePassword(newPassword);
        userRepository.updatePassword(user.id(), passwordEncoder.encode(newPassword), true);
        refreshTokenRepository.revokeAllForUser(user.id());
    }

    public UserRecord requireUser(long userId) {
        return userRepository.findById(userId)
            .orElseThrow(AuthService::invalidCredentials);
    }

    private LoginResult newLoginSession(UserRecord user, String refreshToken) {
        int accessTtlMinutes = bounded(configService.getInt(ConfigKeys.AUTH_ACCESS_TTL_MINUTES, 30), 1, 1440);
        int refreshTtlDays = bounded(configService.getInt(ConfigKeys.AUTH_REFRESH_TTL_DAYS, 7), 1, 365);
        Instant expiresAt = Instant.now().plus(refreshTtlDays, ChronoUnit.DAYS);
        String familyId = TokenUtil.randomToken(24);
        refreshTokenRepository.insert(
            user.id(),
            TokenUtil.sha256Hex(refreshToken),
            familyId,
            expiresAt);
        return new LoginResult(
            user,
            jwtService.issueAccessToken(user, accessTtlMinutes),
            accessTtlMinutes * 60,
            refreshToken,
            refreshTtlDays * 86400,
            expiresAt);
    }

    private RefreshResult rotateRefreshToken(UserRecord user, String familyId) {
        int accessTtlMinutes = bounded(configService.getInt(ConfigKeys.AUTH_ACCESS_TTL_MINUTES, 30), 1, 1440);
        int refreshTtlDays = bounded(configService.getInt(ConfigKeys.AUTH_REFRESH_TTL_DAYS, 7), 1, 365);
        String newRefreshToken = TokenUtil.refreshToken();
        Instant expiresAt = Instant.now().plus(refreshTtlDays, ChronoUnit.DAYS);
        refreshTokenRepository.insert(
            user.id(),
            TokenUtil.sha256Hex(newRefreshToken),
            familyId,
            expiresAt);
        return new RefreshResult(
            user,
            jwtService.issueAccessToken(user, accessTtlMinutes),
            accessTtlMinutes * 60,
            newRefreshToken,
            refreshTtlDays * 86400,
            expiresAt);
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < 8 || password.length() > 128) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "密码长度需为 8-128 个字符");
        }
    }

    private static int bounded(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static ApiException invalidCredentials() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "用户名或密码错误");
    }

    private static ApiException invalidRefresh() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "登录已过期，请重新登录");
    }
}
