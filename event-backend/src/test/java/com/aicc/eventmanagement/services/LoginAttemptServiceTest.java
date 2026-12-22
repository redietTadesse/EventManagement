package com.aicc.eventmanagement.services;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class LoginAttemptServiceTest {

    /** A clock the test can move forward. */
    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2027-01-10T09:00:00Z");
        void advance(Duration by) { now = now.plus(by); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final TestClock clock = new TestClock();
    private final LoginAttemptService service = new LoginAttemptService(clock);

    @Test
    void fifthWrongPasswordLocksTheUsernameForFifteenMinutes() {
        for (int i = 1; i < LoginAttemptService.MAX_FAILURES; i++) {
            assertThat(service.recordFailure("client")).isFalse();
            assertThat(service.lockRemaining("client")).isEmpty();
        }
        assertThat(service.recordFailure("client")).isTrue();
        assertThat(service.lockRemaining("client")).contains(Duration.ofMinutes(15));

        clock.advance(Duration.ofMinutes(14));
        assertThat(service.lockRemaining("client")).contains(Duration.ofMinutes(1));

        clock.advance(Duration.ofMinutes(1));
        assertThat(service.lockRemaining("client")).isEmpty();
        assertThat(service.recordFailure("client")).isFalse();
    }

    @Test
    void usernamesAreCountedWithoutRegardToCaseOrSurroundingSpaces() {
        for (int i = 0; i < LoginAttemptService.MAX_FAILURES; i++) {
            service.recordFailure(i % 2 == 0 ? "Client " : "client");
        }
        assertThat(service.lockRemaining("CLIENT")).isPresent();
        assertThat(service.lockRemaining("someone-else")).isEmpty();
    }

    @Test
    void successClearsEarlierFailures() {
        for (int i = 1; i < LoginAttemptService.MAX_FAILURES; i++) service.recordFailure("client");
        service.recordSuccess("client");
        for (int i = 1; i < LoginAttemptService.MAX_FAILURES; i++) {
            assertThat(service.recordFailure("client")).isFalse();
        }
        assertThat(service.lockRemaining("client")).isEmpty();
    }

    @Test
    void failuresSpreadOverMoreThanTheWindowDoNotLock() {
        for (int i = 0; i < LoginAttemptService.MAX_FAILURES; i++) {
            service.recordFailure("client");
            clock.advance(Duration.ofMinutes(4));
        }
        assertThat(service.lockRemaining("client")).isEmpty();
    }
}
