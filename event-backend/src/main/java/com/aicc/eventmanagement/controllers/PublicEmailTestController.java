package com.aicc.eventmanagement.controllers;

import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.services.EmailService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/v1/email-test")
@RequiredArgsConstructor
public class PublicEmailTestController {

    private static final Duration RECIPIENT_COOLDOWN = Duration.ofSeconds(30);

    private final EmailService emailService;
    private final UserRepository userRepository;
    private final ConcurrentHashMap<Long, Instant> lastAttemptByUser = new ConcurrentHashMap<>();

    @Value("${app.email.public-test-enabled:false}")
    private boolean publicTestEnabled;

    public record TestEmailRequest(
            @NotBlank @Email @Size(max = 254) String recipient) {}

    @GetMapping("/status")
    public ResponseEntity<Map<String, Boolean>> getStatus() {
        return ResponseEntity.ok(Map.of(
                "enabled", publicTestEnabled && emailService.isEmailEnabled()
        ));
    }

    @PostMapping
    public ResponseEntity<Map<String, String>> sendTestEmail(@Valid @RequestBody TestEmailRequest request) {
        if (!publicTestEnabled || !emailService.isEmailEnabled()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Email test is unavailable."));
        }

        var recipient = userRepository.findByEmailIgnoreCase(request.recipient().trim());
        if (recipient.isPresent() && recipient.get().isActive() && allowAttempt(recipient.get().getId())) {
            emailService.sendTestEmail(recipient.get().getEmail());
        }

        return ResponseEntity.accepted().body(Map.of(
                "message", "If this address belongs to an active account, a test email may be sent."
        ));
    }

    private boolean allowAttempt(Long userId) {
        Instant now = Instant.now();
        AtomicBoolean allowed = new AtomicBoolean();
        lastAttemptByUser.compute(userId, (id, previous) -> {
            if (previous == null || !previous.plus(RECIPIENT_COOLDOWN).isAfter(now)) {
                allowed.set(true);
                return now;
            }
            return previous;
        });
        lastAttemptByUser.entrySet().removeIf(entry ->
                !entry.getKey().equals(userId) && !entry.getValue().plus(RECIPIENT_COOLDOWN).isAfter(now));
        return allowed.get();
    }
}
