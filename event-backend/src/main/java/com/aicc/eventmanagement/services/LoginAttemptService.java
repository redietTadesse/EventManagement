package com.aicc.eventmanagement.services;

import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Limits password guessing on the sign-in endpoint.
 *
 * <p>After {@value #MAX_FAILURES} wrong passwords for the same username within {@link #WINDOW},
 * sign-in for that username is refused for {@link #LOCK_TIME}, even with the right password.
 * A successful sign-in clears the count. Usernames that do not exist are counted the same way,
 * so the response never reveals whether an account exists.
 *
 * <p>The counts live in memory, which suits the single backend instance this project runs.
 * A restart clears them.
 */
@Service
public class LoginAttemptService {

    static final int MAX_FAILURES = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final Duration LOCK_TIME = Duration.ofMinutes(15);
    private static final int CLEANUP_THRESHOLD = 10_000;

    private record Attempts(int failures, Instant firstFailure, Instant lockedUntil) {}

    private final ConcurrentHashMap<String, Attempts> attempts = new ConcurrentHashMap<>();
    private final Clock clock;

    public LoginAttemptService() {
        this(Clock.systemUTC());
    }

    LoginAttemptService(Clock clock) {
        this.clock = clock;
    }

    /** Returns how long the username stays locked, or empty when sign-in may be attempted. */
    public Optional<Duration> lockRemaining(String username) {
        Attempts current = attempts.get(key(username));
        Instant now = clock.instant();
        if (current == null || current.lockedUntil() == null || !current.lockedUntil().isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(Duration.between(now, current.lockedUntil()));
    }

    /** Records a wrong password and reports whether this failure locked the username. */
    public boolean recordFailure(String username) {
        Instant now = clock.instant();
        Attempts updated = attempts.compute(key(username), (k, previous) -> {
            boolean fresh = previous == null
                    || (previous.lockedUntil() != null && !previous.lockedUntil().isAfter(now))
                    || previous.firstFailure().plus(WINDOW).isBefore(now);
            int failures = fresh ? 1 : previous.failures() + 1;
            Instant first = fresh ? now : previous.firstFailure();
            Instant lockedUntil = failures >= MAX_FAILURES ? now.plus(LOCK_TIME) : null;
            return new Attempts(failures, first, lockedUntil);
        });
        if (attempts.size() > CLEANUP_THRESHOLD) removeExpired(now);
        return updated.lockedUntil() != null && updated.failures() == MAX_FAILURES;
    }

    /** Clears the count after a successful sign-in. */
    public void recordSuccess(String username) {
        attempts.remove(key(username));
    }

    private void removeExpired(Instant now) {
        attempts.entrySet().removeIf(entry -> {
            Attempts a = entry.getValue();
            boolean lockOver = a.lockedUntil() == null || !a.lockedUntil().isAfter(now);
            return lockOver && a.firstFailure().plus(WINDOW).isBefore(now);
        });
    }

    private static String key(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }
}
