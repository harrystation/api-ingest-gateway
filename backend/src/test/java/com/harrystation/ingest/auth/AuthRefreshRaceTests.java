package com.harrystation.ingest.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TokenUtil;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest
class AuthRefreshRaceTests {

    private static final String PASSWORD = "Password123!";

    @Autowired
    private AuthService authService;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private RefreshTokenRepository refreshTokenRepository;

    @AfterEach
    void resetSpy() {
        Mockito.reset(refreshTokenRepository);
    }

    @Test
    void failedNewTokenInsertRollsBackConsumption() {
        UserRecord user = createUser("rfail-" + suffix());
        String raw = loginRefreshToken(user, PASSWORD);
        String hash = TokenUtil.sha256Hex(raw);
        String familyId = refreshTokenRepository.findByTokenHash(hash).orElseThrow().familyId();

        Mockito.doThrow(new DataAccessResourceFailureException("forced refresh insert failure"))
            .when(refreshTokenRepository)
            .insert(ArgumentMatchers.anyLong(), ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(), ArgumentMatchers.any(Instant.class));

        assertThrows(
            DataAccessResourceFailureException.class,
            () -> authService.refresh(raw));

        Integer consumed = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE token_hash = ? AND consumed_at IS NOT NULL",
            Integer.class,
            hash);
        Integer familyRows = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE family_id = ?",
            Integer.class,
            familyId);
        assertEquals(0, consumed);
        assertEquals(1, familyRows);

        Mockito.reset(refreshTokenRepository);
        AuthService.RefreshResult retried = authService.refresh(raw);
        assertTrue(retried.refreshToken().startsWith("rt_"));
    }

    @Test
    void replayOfConsumedTokenRevokesFamilyPersistently() {
        UserRecord user = createUser("rreplay-" + suffix());
        String raw = loginRefreshToken(user, PASSWORD);
        String familyId = refreshTokenRepository.findByTokenHash(TokenUtil.sha256Hex(raw)).orElseThrow().familyId();

        AuthService.RefreshResult rotated = authService.refresh(raw);
        assertThrows(ApiException.class, () -> authService.refresh(raw));

        Integer active = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE family_id = ? "
                + "AND revoked_at IS NULL AND consumed_at IS NULL",
            Integer.class,
            familyId);
        assertEquals(0, active);
        assertThrows(ApiException.class, () -> authService.refresh(rotated.refreshToken()));
    }

    @Test
    void concurrentRefreshOfSameTokenHasAtMostOneSuccess() throws Exception {
        UserRecord user = createUser("rsame-" + suffix());
        String raw = loginRefreshToken(user, PASSWORD);
        String familyId = refreshTokenRepository.findByTokenHash(TokenUtil.sha256Hex(raw)).orElseThrow().familyId();

        BlockingFindByTokenHash gate = blockFindByTokenHash(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            AtomicInteger successes = new AtomicInteger();
            Future<?> first = executor.submit(() -> refreshCount(raw, successes));
            Future<?> second = executor.submit(() -> refreshCount(raw, successes));
            assertTrue(gate.entered().await(5, TimeUnit.SECONDS));
            gate.release().countDown();
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
            assertEquals(1, successes.get());
        } finally {
            executor.shutdownNow();
            gate.release().countDown();
        }
        Integer active = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE family_id = ? "
                + "AND revoked_at IS NULL AND consumed_at IS NULL",
            Integer.class,
            familyId);
        assertEquals(0, active);
    }

    @Test
    void activeTokenInRevokedFamilyCannotIssueAnotherToken() {
        UserRecord user = createUser("rfamily-" + suffix());
        String oldRaw = loginRefreshToken(user, PASSWORD);
        String familyId = refreshTokenRepository.findByTokenHash(TokenUtil.sha256Hex(oldRaw))
            .orElseThrow()
            .familyId();
        String newRaw = authService.refresh(oldRaw).refreshToken();
        jdbcTemplate.update(
            "UPDATE user_refresh_token SET revoked_at = CURRENT_TIMESTAMP WHERE token_hash = ?",
            TokenUtil.sha256Hex(oldRaw));

        assertThrows(ApiException.class, () -> authService.refresh(newRaw));
        Integer active = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE family_id = ? "
                + "AND revoked_at IS NULL AND consumed_at IS NULL",
            Integer.class,
            familyId);
        assertEquals(0, active);
    }

    @Test
    void concurrentReplayAndNewTokenRefreshCannotLeaveValidToken() throws Exception {
        UserRecord user = createUser("rcombined-" + suffix());
        String oldRaw = loginRefreshToken(user, PASSWORD);
        String familyId = refreshTokenRepository.findByTokenHash(TokenUtil.sha256Hex(oldRaw))
            .orElseThrow()
            .familyId();
        AuthService.RefreshResult rotated = authService.refresh(oldRaw);
        String newRaw = rotated.refreshToken();

        BlockingFindByTokenHash gate = blockFindByTokenHash(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            AtomicInteger successes = new AtomicInteger();
            Future<?> replay = executor.submit(() -> refreshCount(oldRaw, successes));
            Future<?> next = executor.submit(() -> refreshCount(newRaw, successes));
            assertTrue(gate.entered().await(5, TimeUnit.SECONDS));
            gate.release().countDown();
            replay.get(15, TimeUnit.SECONDS);
            next.get(15, TimeUnit.SECONDS);
            assertTrue(successes.get() <= 1);
        } finally {
            executor.shutdownNow();
            gate.release().countDown();
        }
        Integer active = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE family_id = ? "
                + "AND revoked_at IS NULL AND consumed_at IS NULL",
            Integer.class,
            familyId);
        assertEquals(0, active);
    }

    @Test
    void passwordChangeSerializesAgainstRefreshWithStaleTokenSnapshot() throws Exception {
        UserRecord user = createUser("rpass-" + suffix());
        String raw = loginRefreshToken(user, PASSWORD);

        BlockingFindByTokenHash gate = blockFindByTokenHash(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> refresh = executor.submit(() -> assertThrows(
                ApiException.class,
                () -> authService.refresh(raw)));
            assertTrue(gate.entered().await(5, TimeUnit.SECONDS));
            authService.changePassword(user.id(), PASSWORD, "ChangedPassword123!");
            gate.release().countDown();
            refresh.get(15, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            gate.release().countDown();
        }

        Integer active = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE user_id = ? AND revoked_at IS NULL",
            Integer.class,
            user.id());
        assertEquals(0, active);
        assertThrows(ApiException.class, () -> authService.refresh(raw));
        assertEquals(user.username(), login(user, "ChangedPassword123!").user().username());
    }

    @Test
    void accountDisableSerializesAgainstRefreshWithStaleTokenSnapshot() throws Exception {
        UserRecord user = createUser("rdisable-" + suffix());
        String raw = loginRefreshToken(user, PASSWORD);

        BlockingFindByTokenHash gate = blockFindByTokenHash(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> refresh = executor.submit(() -> assertThrows(
                ApiException.class,
                () -> authService.refresh(raw)));
            assertTrue(gate.entered().await(5, TimeUnit.SECONDS));
            userService.update(user.id(), null, false, 0L);
            gate.release().countDown();
            refresh.get(15, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            gate.release().countDown();
        }

        Integer active = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE user_id = ? AND revoked_at IS NULL",
            Integer.class,
            user.id());
        assertEquals(0, active);
        assertEquals(false, userRepository.findById(user.id()).orElseThrow().enabled());
        assertThrows(ApiException.class, () -> authService.refresh(raw));
    }

    private BlockingFindByTokenHash blockFindByTokenHash(int expectedCalls) {
        CountDownLatch entered = new CountDownLatch(expectedCalls);
        CountDownLatch release = new CountDownLatch(1);
        Mockito.doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return result;
        }).when(refreshTokenRepository).findByTokenHash(ArgumentMatchers.anyString());
        return new BlockingFindByTokenHash(entered, release);
    }

    private void refreshCount(String raw, AtomicInteger successes) {
        try {
            authService.refresh(raw);
            successes.incrementAndGet();
        } catch (ApiException ex) {
            // Expected for the losing concurrent refresh.
        }
    }

    private AuthService.LoginResult login(UserRecord user, String password) {
        return authService.login(user.username(), password, "127.0.0.1");
    }

    private String loginRefreshToken(UserRecord user, String password) {
        return login(user, password).refreshToken();
    }

    private UserRecord createUser(String username) {
        long id = userRepository.insert(
            username,
            passwordEncoder.encode(PASSWORD),
            "USER",
            true,
            false);
        return userRepository.findById(id).orElseThrow();
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record BlockingFindByTokenHash(CountDownLatch entered, CountDownLatch release) {
    }
}
