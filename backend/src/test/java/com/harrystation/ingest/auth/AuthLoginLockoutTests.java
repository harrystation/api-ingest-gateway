package com.harrystation.ingest.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.config.SystemConfigService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
@Import(AuthLoginLockoutTests.ClockConfig.class)
class AuthLoginLockoutTests {

    private static final String PASSWORD = "Password123!";

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        }
    }

    static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private SystemConfigService configService;

    @Autowired
    private MutableClock clock;

    @AfterEach
    void restoreConfig() {
        configService.updateValues(
            Map.of(
                "auth.login.max-failures", "5",
                "auth.login.lock-minutes", "15"),
            "test");
    }

    @Test
    void usernameLockoutAndClockRecovery() throws Exception {
        configureLockout(2, 1);
        UserRecord user = createUser("lock-" + suffix());
        String ip = "10.11.0." + suffixNumber();

        login(user.username(), "WrongPassword!", ip).andExpect(status().isUnauthorized());
        login(user.username(), "WrongPassword!", ip).andExpect(status().isUnauthorized());
        login(user.username(), PASSWORD, ip)
            .andExpect(status().isTooManyRequests())
            .andExpect(header().exists("Retry-After"))
            .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"));

        clock.advance(Duration.ofMinutes(1).plusSeconds(1));
        login(user.username(), PASSWORD, ip).andExpect(status().isOk());
    }

    @Test
    void successfulLoginClearsFailureCount() throws Exception {
        configureLockout(3, 1);
        UserRecord user = createUser("clear-" + suffix());
        String ip = "10.12.0." + suffixNumber();

        login(user.username(), "WrongPassword!", ip).andExpect(status().isUnauthorized());
        login(user.username(), "WrongPassword!", ip).andExpect(status().isUnauthorized());
        login(user.username(), PASSWORD, ip).andExpect(status().isOk());
        login(user.username(), "WrongPassword!", ip).andExpect(status().isUnauthorized());
        login(user.username(), "WrongPassword!", ip).andExpect(status().isUnauthorized());
        login(user.username(), PASSWORD, ip).andExpect(status().isOk());
    }

    @Test
    void ipFailureCounterAlsoLocksNewUsernames() throws Exception {
        configureLockout(3, 1);
        UserRecord user = createUser("ipuser-" + suffix());
        String ip = "10.13.0." + suffixNumber();
        String missing = "missing-" + suffix();
        login(missing + "a", PASSWORD, ip).andExpect(status().isUnauthorized());
        login(missing + "b", PASSWORD, ip).andExpect(status().isUnauthorized());
        login(missing + "c", PASSWORD, ip).andExpect(status().isUnauthorized());
        login(user.username(), PASSWORD, ip)
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"));
    }

    @Test
    void verificationFailureCachesAreBounded() {
        LoginFailureService service = new LoginFailureService(configService, clock);
        int limit = LoginFailureService.MAX_TRACKED_KEYS;
        for (int i = 0; i < limit + 200; i++) {
            service.onFailure("bounded-user-" + i, "bounded-ip-" + i);
        }
        assertTrue(service.trackedUsernameEntries() <= limit);
        assertTrue(service.trackedAddressEntries() <= limit);
        assertEquals(limit, service.trackedUsernameEntries());
        assertEquals(limit, service.trackedAddressEntries());
    }

    private void configureLockout(int maxFailures, int lockMinutes) {
        configService.updateValues(
            Map.of(
                "auth.login.max-failures", Integer.toString(maxFailures),
                "auth.login.lock-minutes", Integer.toString(lockMinutes)),
            "test");
    }

    private ResultActions login(String username, String password, String ip) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
            .with(request -> {
                request.setRemoteAddr(ip);
                return request;
            })
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"));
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

    private static int suffixNumber() {
        return Math.abs(UUID.randomUUID().hashCode() % 200) + 1;
    }
}
