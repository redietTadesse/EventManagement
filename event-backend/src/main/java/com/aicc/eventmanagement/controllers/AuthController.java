package com.aicc.eventmanagement.controllers;

import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.enums.VendorApplicationStatus;
import com.aicc.eventmanagement.entities.VendorApplication;
import com.aicc.eventmanagement.payload.JwtResponse;
import com.aicc.eventmanagement.payload.LoginRequest;
import com.aicc.eventmanagement.payload.SignupRequest;
import com.aicc.eventmanagement.payload.UserResponse;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VendorApplicationRepository;
import com.aicc.eventmanagement.security.JwtUtils;
import com.aicc.eventmanagement.services.LoginAttemptService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;

/**
 * Handles password sign-in and public client registration. Public registration can create client accounts
 * only; staff and vendor accounts are created through administrator workflows.
 */
@Slf4j
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @Autowired
    UserRepository userRepository;

    @Autowired
    VendorApplicationRepository vendorApplicationRepository;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    JwtUtils jwtUtils;

    @Autowired
    LoginAttemptService loginAttempts;

    /** Signs in active users; pending vendor applicants get a status message only when their password matches. */
    @PostMapping("/login")
    public ResponseEntity<?> authenticateUser(@RequestBody LoginRequest loginRequest, HttpServletRequest request) {
        String identifier = loginRequest.getUsername() == null ? "" : loginRequest.getUsername().strip();
        boolean email = identifier.contains("@");
        User user = userRepository.findByUsername(identifier).orElse(null);
        if (user == null && email) user = userRepository.findByEmailIgnoreCase(identifier).orElse(null);
        VendorApplication pending = user == null ? (email
                ? vendorApplicationRepository.findTopByEmailIgnoreCaseAndStatusOrderByIdDesc(identifier, VendorApplicationStatus.PENDING)
                : vendorApplicationRepository.findFirstByUsernameAndStatus(identifier, VendorApplicationStatus.PENDING))
                .orElse(null) : null;
        String username = user != null ? user.getUsername() : pending != null ? pending.getUsername() : identifier;
        var locked = loginAttempts.lockRemaining(username);
        if (locked.isPresent()) {
            log.warn("Refused sign-in for locked username '{}' from {}", forLog(username), clientAddress(request));
            return tooManyAttempts(locked.get());
        }

        String password = loginRequest.getPassword();
        if (pending != null && password != null && pending.getPasswordHash() != null
                && encoder.matches(password, pending.getPasswordHash())) {
            loginAttempts.recordSuccess(username);
            return ResponseEntity.status(403).body(
                    "Your vendor application is still awaiting approval. You can sign in once an administrator approves it.");
        }

        if (user == null || password == null || !encoder.matches(password, user.getPasswordHash())) {
            boolean nowLocked = loginAttempts.recordFailure(username);
            log.warn("Failed sign-in for username '{}' from {}", forLog(username), clientAddress(request));
            if (nowLocked) {
                Duration lock = loginAttempts.lockRemaining(username).orElse(Duration.ofMinutes(1));
                log.warn("Username '{}' locked for {} minutes after repeated failed sign-ins",
                        forLog(username), lock.toMinutes());
                return tooManyAttempts(lock);
            }
            return ResponseEntity.badRequest().body("Invalid username, email, or password.");
        }
        loginAttempts.recordSuccess(username);
        if (!user.isActive()) return ResponseEntity.status(403).body("This account is inactive. Contact the administrator.");

        String jwt = jwtUtils.generateJwtToken(user.getUsername(), user.getRole().name(), user.getTokenVersion());
        return ResponseEntity.ok(new JwtResponse(jwt, UserResponse.from(user)));
    }

    private static ResponseEntity<String> tooManyAttempts(Duration remaining) {
        long minutes = Math.max(1, (remaining.toSeconds() + 59) / 60);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1, remaining.toSeconds())))
                .body("Too many failed sign-in attempts. Try again in " + minutes
                        + (minutes == 1 ? " minute." : " minutes."));
    }

    /** Keeps user-supplied text from forging extra log lines. */
    private static String forLog(String value) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\r\\n\\t]", "_");
        return clean.length() > 60 ? clean.substring(0, 60) + "..." : clean;
    }

    /** Best-effort client address for logs; behind a proxy the forwarded header names the original client. */
    private static String clientAddress(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String remote = request.getRemoteAddr();
        return forwarded == null || forwarded.isBlank() ? remote : forLog(forwarded) + " via " + remote;
    }

    /** Creates only client accounts, preventing public requests from provisioning staff or vendor roles. */
    @PostMapping("/register")
    public ResponseEntity<?> registerUser(@Valid @RequestBody SignupRequest signUpRequest) {
        // Public self-registration may only create CLIENT accounts.
        // Vendor and Coordinator accounts are provisioned by administration (see db/admin_seed.sql).
        if (signUpRequest.getRole() != Role.CLIENT) {
            return ResponseEntity.badRequest()
                    .body("Error: Only client accounts can self-register. Staff accounts are created by administration.");
        }

        if (userRepository.existsByUsername(signUpRequest.getUsername())) {
            return ResponseEntity.badRequest().body("Error: Username is already taken!");
        }

        if (userRepository.existsByEmail(signUpRequest.getEmail())) {
            return ResponseEntity.badRequest().body("Error: Email is already in use!");
        }

        User user = User.builder()
                .username(signUpRequest.getUsername())
                .email(signUpRequest.getEmail())
                .passwordHash(encoder.encode(signUpRequest.getPassword()))
                .fullName(signUpRequest.getFullName())
                .role(Role.CLIENT)
                .isActive(true)
                .build();

        userRepository.save(user);

        return ResponseEntity.ok("User registered successfully!");
    }
}
