package com.harrystation.ingest.auth;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.token.ApiTokenRepository;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthService authService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final TransactionTemplate transactionTemplate;
    private final AdminMembershipGuard adminMembershipGuard;
    private final AdminAuditService auditService;
    private final ApiTokenRepository apiTokenRepository;

    public UserService(
        UserRepository userRepository,
        PasswordEncoder passwordEncoder,
        AuthService authService,
        RefreshTokenRepository refreshTokenRepository,
        TransactionTemplate transactionTemplate,
        AdminMembershipGuard adminMembershipGuard,
        AdminAuditService auditService,
        ApiTokenRepository apiTokenRepository
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.authService = authService;
        this.refreshTokenRepository = refreshTokenRepository;
        this.transactionTemplate = transactionTemplate;
        this.adminMembershipGuard = adminMembershipGuard;
        this.auditService = auditService;
        this.apiTokenRepository = apiTokenRepository;
    }

    public List<UserRecord> list() {
        return userRepository.findAll();
    }

    public PageResponse<UserRecord> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        String username,
        String role,
        Boolean enabled
    ) {
        return userRepository.page(page, pageSize, sort, direction, username, role, enabled);
    }

    public UserRecord get(long id) {
        return userRepository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "用户不存在"));
    }

    public UserRecord create(String rawUsername, String password, String rawRole, Boolean rawEnabled) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (!username.matches("[A-Za-z0-9_.-]{3,64}")) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "用户名需为 3-64 位字母、数字、点、下划线或短横线");
        }
        if (userRepository.findByUsername(username).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "用户名已存在");
        }
        String role = normalizeRole(rawRole == null ? "USER" : rawRole);
        String hash = passwordEncoder.encode(requirePassword(password));
        boolean enabled = rawEnabled == null || rawEnabled;
        try {
            return transactionTemplate.execute(status -> {
                long id = userRepository.insert(username, hash, role, enabled, true);
                UserRecord user = get(id);
                auditService.recordSuccess(
                    "USER_CREATE",
                    "user",
                    Long.toString(id),
                    "username=" + username + ", role=" + role + ", enabled=" + enabled);
                return user;
            });
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "用户名已存在");
        }
    }

    public UserRecord update(long id, String rawRole, Boolean rawEnabled, long actorId) {
        return transactionTemplate.execute(status -> {
            // Serialize the enabled-admin count check and the membership
            // change on one shared database row, even across instances. Lock
            // the guard before any user row to keep lock acquisition ordered.
            adminMembershipGuard.lock();
            UserRecord existing = userRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "用户不存在"));
            String role = rawRole == null ? existing.role() : normalizeRole(rawRole);
            boolean enabled = rawEnabled == null ? existing.enabled() : rawEnabled;

            if (id == actorId && !enabled) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "不能停用当前登录账号");
            }
            boolean removingAdmin = existing.isAdmin() && (!"ADMIN".equalsIgnoreCase(role) || !enabled);
            if (removingAdmin && existing.enabled() && userRepository.countEnabledAdmins() <= 1) {
                throw new ApiException(HttpStatus.CONFLICT, "LAST_ADMIN", "至少需要保留一个启用的管理员");
            }

            boolean changed = false;
            if (!existing.role().equalsIgnoreCase(role)) {
                userRepository.updateRole(id, role);
                changed = true;
            }
            if (existing.enabled() != enabled) {
                userRepository.updateEnabled(id, enabled);
                changed = true;
            }
            if (changed) {
                // Role/state changes invalidate access tokens via token_version and
                // must not leave a refresh path for an old session.
                refreshTokenRepository.revokeAllForUser(id);
            }
            int userTokensRevoked = 0;
            if (existing.enabled() && !enabled) {
                // Lock order: user row (already held) -> USER-owned tokens.
                // ADMIN tokens have no owner and are deliberately untouched.
                userTokensRevoked = apiTokenRepository.revokeUserTokensByOwner(id);
            }
            UserRecord updated = get(id);
            auditService.recordSuccess(
                "USER_UPDATE",
                "user",
                Long.toString(id),
                "role=" + updated.role() + ", enabled=" + updated.enabled()
                    + ", userTokensRevoked=" + userTokensRevoked);
            return updated;
        });
    }

    public void resetPassword(long id, String newPassword) {
        authService.adminResetPassword(id, newPassword);
    }

    private static String normalizeRole(String role) {
        String normalized = role == null ? "USER" : role.trim().toUpperCase();
        if (!"ADMIN".equals(normalized) && !"USER".equals(normalized)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "角色只能是 ADMIN 或 USER");
        }
        return normalized;
    }

    private static String requirePassword(String password) {
        return PasswordPolicy.requireValid(password);
    }
}
