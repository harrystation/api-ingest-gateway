package com.harrystation.ingest.auth;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * In-memory, bounded login failure tracking for usernames and client IPs.
 * Counters are intentionally not persisted across application restarts.
 */
@Service
public class LoginFailureService {

    static final int MAX_TRACKED_KEYS = 4096;
    private static final int MAX_KEY_LENGTH = 256;

    public record LockState(boolean locked, long retryAfterSeconds) {
        public static LockState unlocked() {
            return new LockState(false, 0);
        }
    }

    private final SystemConfigService configService;
    private final Clock clock;
    private final BoundedAttemptMap usernames = new BoundedAttemptMap(MAX_TRACKED_KEYS);
    private final BoundedAttemptMap addresses = new BoundedAttemptMap(MAX_TRACKED_KEYS);

    public LoginFailureService(SystemConfigService configService, Clock clock) {
        this.configService = configService;
        this.clock = clock;
    }

    public LockState check(String rawUsername, String rawIp) {
        long now = clock.millis();
        long remaining = 0;
        String username = key(rawUsername);
        String ip = key(rawIp);
        if (username != null) {
            remaining = Math.max(remaining, usernames.remainingLockMillis(username, now));
        }
        if (ip != null) {
            remaining = Math.max(remaining, addresses.remainingLockMillis(ip, now));
        }
        if (remaining <= 0) {
            return LockState.unlocked();
        }
        long seconds = Math.max(1, (remaining + 999) / 1000);
        return new LockState(true, seconds);
    }

    public void onSuccess(String rawUsername, String rawIp) {
        String username = key(rawUsername);
        String ip = key(rawIp);
        if (username != null) {
            usernames.remove(username);
        }
        if (ip != null) {
            addresses.remove(ip);
        }
    }

    public void onFailure(String rawUsername, String rawIp) {
        int maxFailures = Math.max(1, configService.getInt(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, 5));
        int lockMinutes = Math.max(1, configService.getInt(ConfigKeys.AUTH_LOGIN_LOCK_MINUTES, 15));
        long now = clock.millis();
        long lockMillis = lockMinutes * 60_000L;
        String username = key(rawUsername);
        String ip = key(rawIp);
        if (username != null) {
            usernames.recordFailure(username, now, maxFailures, lockMillis);
        }
        if (ip != null) {
            addresses.recordFailure(ip, now, maxFailures, lockMillis);
        }
    }

    int trackedUsernameEntries() {
        return usernames.size();
    }

    int trackedAddressEntries() {
        return addresses.size();
    }

    private static String key(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        return value.length() > MAX_KEY_LENGTH ? value.substring(0, MAX_KEY_LENGTH) : value;
    }

    private static final class Attempt {
        private long failures;
        private long lockedUntilMillis;
    }

    private static final class BoundedAttemptMap {
        private final LinkedHashMap<String, Attempt> entries;

        private BoundedAttemptMap(int maxEntries) {
            this.entries = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Attempt> eldest) {
                    return size() > maxEntries;
                }
            };
        }

        synchronized long remainingLockMillis(String key, long now) {
            Attempt attempt = entries.get(key);
            if (attempt == null) {
                return 0;
            }
            if (attempt.lockedUntilMillis > now) {
                return attempt.lockedUntilMillis - now;
            }
            if (attempt.lockedUntilMillis > 0) {
                entries.remove(key);
            }
            return 0;
        }

        synchronized void recordFailure(String key, long now, int maxFailures, long lockMillis) {
            Attempt attempt = entries.computeIfAbsent(key, ignored -> new Attempt());
            if (attempt.lockedUntilMillis > now) {
                return;
            }
            if (attempt.lockedUntilMillis > 0) {
                entries.remove(key);
                attempt = new Attempt();
                entries.put(key, attempt);
            }
            attempt.failures++;
            if (attempt.failures >= maxFailures) {
                attempt.lockedUntilMillis = now + lockMillis;
            }
        }

        synchronized void remove(String key) {
            entries.remove(key);
        }

        synchronized int size() {
            return entries.size();
        }
    }
}
