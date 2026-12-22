package com.aicc.eventmanagement.controllers;

import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.payload.UserResponse;
import com.aicc.eventmanagement.repositories.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Returns and updates the signed-in user's own profile; callers cannot reach another user's profile.
 */
@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "User Management", description = "Endpoints for the current authenticated user")
public class UserController {

    private final UserRepository userRepository;

    @GetMapping("/me")
    @Operation(summary = "Get current user", description = "Returns the authenticated user's profile (id, role, name)")
    public ResponseEntity<UserResponse> me(@AuthenticationPrincipal UserDetails principal) {
        User user = userRepository.findByUsername(principal.getUsername()).orElse(null);
        if (user == null) {
            throw new RuntimeException("User not found");
        }
        log.info("Fetching profile for user: {}", user.getUsername());
        return ResponseEntity.ok(UserResponse.from(user));
    }

    public record EmailNotificationsRequest(@jakarta.validation.constraints.NotNull Boolean enabled) {}

    /** Turns workflow notification emails on or off for the signed-in person only. */
    @PatchMapping("/me/email-notifications")
    @Operation(summary = "Turn notification emails on or off",
            description = "In-app notifications continue either way; password and account emails are always sent.")
    public ResponseEntity<UserResponse> setEmailNotifications(
            @jakarta.validation.Valid @RequestBody EmailNotificationsRequest request,
            @AuthenticationPrincipal UserDetails principal) {
        User user = userRepository.findByUsername(principal.getUsername())
                .orElseThrow(() -> new org.springframework.security.access.AccessDeniedException("Account unavailable."));
        user.setEmailNotifications(request.enabled());
        return ResponseEntity.ok(UserResponse.from(userRepository.save(user)));
    }
}