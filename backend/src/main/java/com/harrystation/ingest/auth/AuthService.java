package com.harrystation.ingest.auth;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TokenUtil;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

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

    private enum RefreshStatus {
        SUCCESS,
        INVALID,
        REPLAY,
        USER_DISABLED
    }

    private record RefreshAttempt(RefreshStatus status, RefreshResult result) {
        private static RefreshAttempt invalid() {
            return new RefreshAttempt(RefreshStatus.INVALID, null);
        }

        private static RefreshAttempt replay() {
            return new RefreshAttempt(RefreshStatus.REPLAY, null);
        }

        private static RefreshAttempt userDisabled() {
            return new RefreshAttempt(RefreshStatus.USER_DISABLED, null);
        }

        private static RefreshAttempt success(RefreshResult result) {
            return new RefreshAttempt(RefreshStatus.SUCCESS, result);
        }
    }

    private record LoginAttempt(LoginResult result, boolean accountDisabled) {
        private static LoginAttempt invalid() {
            return new LoginAttempt(null, false);
        }

        private static LoginAttempt disabled() {
            return new LoginAttempt(null, true);
        }

        private static LoginAttempt success(LoginResult result) {
            return new LoginAttempt(result, false);
        }
    }

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final SystemConfigService configService;
    private final LoginFailureService loginFailureService;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final AdminAuditService auditService;

    public AuthService(
        UserRepository userRepository,
        RefreshTokenRepository refreshTokenRepository,
        JwtService jwtService,
        PasswordEncoder passwordEncoder,
        SystemConfigService configService,
        LoginFailureService loginFailureService,
        TransactionTemplate transactionTemplate,
        Clock clock,
        AdminAuditService auditService
    ) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.jwtService = jwtService;
        this.passwordEncoder = passwordEncoder;
        this.configService = configService;
        this.loginFailureService = loginFailureService;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.auditService = auditService;
    }

    public LoginResult login(String rawUsername, String rawPassword, String clientIp) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (username.isEmpty() || rawPassword == null || rawPassword.isEmpty()) {
            throw invalidCredentials();
        }
        LoginFailureService.LockState lock = loginFailureService.check(username, clientIp);
        if (lock.locked()) {
            throw loginLocked(lock.retryAfterSeconds());
        }
        LoginAttempt attempt = transactionTemplate.execute(status -> loginInTransaction(username, rawPassword));
        if (attempt == null) {
            throw new IllegalStateException("登录事务未返回结果");
        }
        if (attempt.result() != null) {
            loginFailureService.onSuccess(username, clientIp);
            return attempt.result();
        }
        if (attempt.accountDisabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "账号已停用");
        }
        loginFailureService.onFailure(username, clientIp);
        throw invalidCredentials();
    }

    private LoginAttempt loginInTransaction(String username, String rawPassword) {
        UserRecord user = userRepository.findByUsernameForUpdate(username).orElse(null);
        if (user == null || !passwordEncoder.matches(rawPassword, user.passwordHash())) {
            return LoginAttempt.invalid();
        }
        if (!user.enabled()) {
            return LoginAttempt.disabled();
        }
        int accessTtlMinutes = accessTtlMinutes();
        int refreshTtlDays = refreshTtlDays();
        String refreshToken = TokenUtil.refreshToken();
        Instant refreshExpiresAt = clock.instant().plus(refreshTtlDays, ChronoUnit.DAYS);
        refreshTokenRepository.insert(
            user.id(),
            TokenUtil.sha256Hex(refreshToken),
            TokenUtil.randomToken(24),
            refreshExpiresAt);
        return LoginAttempt.success(new LoginResult(
            user,
            jwtService.issueAccessToken(user, accessTtlMinutes),
            accessTtlMinutes * 60,
            refreshToken,
            refreshTtlDays * 86400,
            refreshExpiresAt));
    }

    public RefreshResult refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw invalidRefresh();
        }
        String tokenHash = TokenUtil.sha256Hex(rawRefreshToken.trim());
        RefreshAttempt attempt = transactionTemplate.execute(status -> rotateInTransaction(tokenHash));
        if (attempt == null || attempt.status() != RefreshStatus.SUCCESS) {
            throw invalidRefresh();
        }
        return attempt.result();
    }

    private RefreshAttempt rotateInTransaction(String tokenHash) {
        RefreshTokenRecord candidate = refreshTokenRepository.findByTokenHash(tokenHash).orElse(null);
        if (candidate == null) {
            return RefreshAttempt.invalid();
        }
        UserRecord user = userRepository.findByIdForUpdate(candidate.userId()).orElse(null);
        if (user == null) {
            return RefreshAttempt.invalid();
        }
        RefreshTokenRecord record = refreshTokenRepository.findByTokenHashForUpdate(tokenHash).orElse(null);
        if (record == null || record.userId() != user.id()) {
            return RefreshAttempt.invalid();
        }
        if (record.consumedAt() != null) {
            refreshTokenRepository.revokeFamily(record.familyId());
            return RefreshAttempt.replay();
        }
        if (record.revokedAt() != null
            || record.expiresAt() == null
            || !record.expiresAt().isAfter(clock.instant())) {
            return RefreshAttempt.invalid();
        }
        if (refreshTokenRepository.familyHasRevokedToken(record.familyId())) {
            refreshTokenRepository.revokeFamily(record.familyId());
            return RefreshAttempt.invalid();
        }
        if (!user.enabled()) {
            refreshTokenRepository.revokeFamily(record.familyId());
            return RefreshAttempt.userDisabled();
        }
        if (!refreshTokenRepository.consume(record.id())) {
            refreshTokenRepository.revokeFamily(record.familyId());
            return RefreshAttempt.replay();
        }

        int accessTtlMinutes = accessTtlMinutes();
        int refreshTtlDays = refreshTtlDays();
        String newRefreshToken = TokenUtil.refreshToken();
        Instant refreshExpiresAt = clock.instant().plus(refreshTtlDays, ChronoUnit.DAYS);
        refreshTokenRepository.insert(
            user.id(),
            TokenUtil.sha256Hex(newRefreshToken),
            record.familyId(),
            refreshExpiresAt);
        return RefreshAttempt.success(new RefreshResult(
            user,
            jwtService.issueAccessToken(user, accessTtlMinutes),
            accessTtlMinutes * 60,
            newRefreshToken,
            refreshTtlDays * 86400,
            refreshExpiresAt));
    }

    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        String tokenHash = TokenUtil.sha256Hex(rawRefreshToken.trim());
        transactionTemplate.executeWithoutResult(status -> {
            RefreshTokenRecord candidate = refreshTokenRepository.findByTokenHash(tokenHash).orElse(null);
            if (candidate == null) {
                return;
            }
            userRepository.findByIdForUpdate(candidate.userId());
            RefreshTokenRecord record = refreshTokenRepository.findByTokenHashForUpdate(tokenHash).orElse(null);
            if (record != null) {
                refreshTokenRepository.revokeFamily(record.familyId());
            }
        });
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
        transactionTemplate.executeWithoutResult(status -> {
            UserRecord user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(AuthService::invalidCredentials);
            if (oldPassword == null || !passwordEncoder.matches(oldPassword, user.passwordHash())) {
                throw invalidOldPassword();
            }
            validatePassword(newPassword);
            if (passwordEncoder.matches(newPassword, user.passwordHash())) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "新密码不能与旧密码相同");
            }
            userRepository.updatePassword(user.id(), passwordEncoder.encode(newPassword), false);
            refreshTokenRepository.revokeAllForUser(user.id());
        });
    }

    public void adminResetPassword(long userId, String newPassword) {
        transactionTemplate.executeWithoutResult(status -> {
            UserRecord user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "用户不存在"));
            validatePassword(newPassword);
            userRepository.updatePassword(user.id(), passwordEncoder.encode(newPassword), true);
            refreshTokenRepository.revokeAllForUser(user.id());
            auditService.recordSuccess(
                "PASSWORD_RESET",
                "user",
                Long.toString(user.id()),
                "密码已修改");
        });
    }

    public UserRecord requireUser(long userId) {
        return userRepository.findById(userId)
            .orElseThrow(AuthService::invalidCredentials);
    }

    private int accessTtlMinutes() {
        return bounded(configService.getInt(ConfigKeys.AUTH_ACCESS_TTL_MINUTES, 30), 1, 1440);
    }

    private int refreshTtlDays() {
        return bounded(configService.getInt(ConfigKeys.AUTH_REFRESH_TTL_DAYS, 7), 1, 365);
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

    private static ApiException invalidOldPassword() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD", "旧密码不正确");
    }

    private static ApiException invalidRefresh() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "登录已过期，请重新登录");
    }

    private static ApiException loginLocked(long retryAfterSeconds) {
        return new ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "LOGIN_LOCKED",
            "登录失败次数过多，请稍后再试",
            null,
            null,
            (int) Math.min(Integer.MAX_VALUE, Math.max(1, retryAfterSeconds)),
            null);
    }
}
