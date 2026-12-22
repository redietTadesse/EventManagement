package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.PasswordRecovery;
import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.repositories.PasswordRecoveryRepository;
import com.aicc.eventmanagement.repositories.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

/** Issues single-use password-reset links and applies validated password changes. */
@Service @RequiredArgsConstructor
public class PasswordRecoveryService {
    private final UserRepository users;
    private final PasswordRecoveryRepository recoveries;
    private final PasswordEncoder encoder;
    private final ApplicationEventPublisher events;
    private final SecureRandom random = new SecureRandom();
    public record Requested(String email) {}

    /** Queues account lookup asynchronously so responses do not reveal account existence. */
    @Transactional
    public void request(String email) {
        // Lookup happens asynchronously, keeping the public response independent
        // of whether the supplied address belongs to an account.
        events.publishEvent(new Requested(email.strip()));
    }

    /** Creates and emails a rate-limited, expiring reset token for an active account. */
    @Transactional
    public void sendLink(String email) {
        var account = users.findByEmailIgnoreCase(email).orElse(null);
        if (account == null) return;
        var user = users.findForPasswordUpdate(account.getId()).orElse(null);
        if (user == null || !user.isActive()) return;
        Instant now = Instant.now();
        var recovery = recoveries.findForUpdate(user.getId()).orElseGet(PasswordRecovery::new);
        if (recovery.getRequestedAt() != null && recovery.getRequestedAt().plus(Duration.ofMinutes(5)).isAfter(now)) return;
        issueLink(user, recovery, now, "Reset your AICC password",
                "A password reset was requested for your AICC account. If you did not request this, ignore this email; your password has not changed.");
    }

    /** Issues a setup link while the newly created vendor account is still in its creation transaction. */
    void sendVendorSetupLink(User user, String title) {
        issueLink(user, new PasswordRecovery(), Instant.now(), title,
                "Your vendor account is ready. Your username is " + user.getUsername() + ". "
                        + "Open the link below to choose your password, then sign in through the vendor portal. "
                        + "If the link expires, use Forgot password on the vendor sign-in page.");
    }

    private void issueLink(User user, PasswordRecovery recovery, Instant now, String title, String message) {
        byte[] bytes = new byte[32]; random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        recovery.setUserId(user.getId()); recovery.setTokenHash(hash(token));
        recovery.setRequestedAt(now); recovery.setExpiresAt(now.plus(Duration.ofMinutes(30)));
        recoveries.save(recovery);
        events.publishEvent(new NotificationService.EmailRequested(user.getEmail(), title,
                message + " This link expires in 30 minutes and can be used once.",
                "/reset-password#token=" + token, true));
    }

    /** Issues a setup link for a coordinator account an administrator just created. */
    @Transactional
    public void sendStaffSetupLink(User user) {
        issueLink(user, new PasswordRecovery(), Instant.now(), "Your AICC coordinator account is ready",
                "An AICC administrator created a coordinator account for you. Your username is " + user.getUsername() + ". "
                        + "Open the link below to choose your password, then sign in. "
                        + "If the link expires, use Forgot password on the sign-in page.");
    }

    /** Consumes a valid reset token, changes the password, and invalidates old sessions. */
    @Transactional
    public void reset(String token, String password) {
        Long userId = recoveries.findUserIdByTokenHash(hash(token)).orElseThrow(this::invalid);
        // All requests lock the user first. Concurrent requests cannot consume a
        // link twice or issue a second valid link during the same cooldown.
        var user = users.findForPasswordUpdate(userId).orElseThrow(this::invalid);
        var recovery = recoveries.findForUpdate(user.getId()).orElseThrow(this::invalid);
        if (!user.isActive() || !recovery.getTokenHash().equals(hash(token)) || !recovery.getExpiresAt().isAfter(Instant.now()))
            throw invalid();
        user.setPasswordHash(encoder.encode(password));
        user.setTokenVersion(user.getTokenVersion() + 1);
        users.save(user); recoveries.delete(recovery);
        events.publishEvent(new NotificationService.EmailRequested(user.getEmail(), "Your AICC password changed",
                "Your password was reset and previous sign-in sessions were ended. Sign in using your new password."
                        + " If you did not make this change, contact AICC immediately.", "/login", true));
    }

    private BusinessException invalid() { return new BusinessException("This reset link is invalid or has expired. Request a new link.", "INVALID_RESET_LINK"); }
    private static String hash(String token) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
