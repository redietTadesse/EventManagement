package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.AppNotification.Destination;
import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.entities.VendorApplication;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.enums.VendorApplicationStatus;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.payload.VendorApplyRequest;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VendorApplicationRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import com.aicc.eventmanagement.util.CategoryUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.context.ApplicationEventPublisher;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/** Handles public vendor applications and the administrator approval or rejection flow. */
@Service
@RequiredArgsConstructor
@Slf4j
public class VendorApplicationService {

    private static final Duration EMAIL_LINK_LIFETIME = Duration.ofHours(24);
    private static final Duration RESEND_COOLDOWN = Duration.ofMinutes(5);

    private final VendorApplicationRepository applicationRepository;
    private final UserRepository userRepository;
    private final VendorRepository vendorRepository;
    private final PasswordEncoder passwordEncoder;
    private final NotificationService notifications;
    private final ApplicationEventPublisher events;
    private final SecureRandom random = new SecureRandom();

    /** Stores the application and optional Fayda completion time. No user or vendor exists yet. */
    @Transactional
    public VendorApplication submit(VendorApplyRequest req, Instant faydaVerifiedAt) {
        String email = req.getEmail().trim();

        if (Boolean.TRUE.equals(userRepository.existsByEmail(email))) {
            throw new BusinessException("Email already registered", "EMAIL_TAKEN");
        }
        if (applicationRepository.existsByEmailIgnoreCaseAndStatus(email, VendorApplicationStatus.PENDING)) {
            throw new BusinessException(
                    "An application with this email is already awaiting review", "APPLICATION_PENDING");
        }

        VendorApplication application = VendorApplication.builder()
                .companyName(req.getCompanyName().trim())
                .contactPerson(req.getContactPerson().trim())
                .email(email)
                .phone(req.getPhone().trim())
                .serviceCategory(requireKnownCategory(req.getServiceCategory()))
                .description(req.getDescription().trim())
                .website(req.getWebsite() == null || req.getWebsite().isBlank() ? null : req.getWebsite().trim())
                .establishedYear(req.getEstablishedYear())
                .username(uniqueUsernameFromEmail(email))
                .faydaSandboxVerifiedAt(faydaVerifiedAt)
                .status(VendorApplicationStatus.PENDING)
                .build();

        sendVerificationLink(application, Instant.now());
        return applicationRepository.save(application);
    }

    @Transactional
    public void resendEmailVerification(String email) {
        var application = applicationRepository.findFirstByEmailIgnoreCaseAndStatusOrderByIdDesc(
                email.strip(), VendorApplicationStatus.PENDING).orElse(null);
        if (application == null || application.getEmailVerifiedAt() != null) return;
        Instant now = Instant.now();
        Instant expiresAt = application.getEmailVerificationExpiresAt();
        if (expiresAt != null && expiresAt.isAfter(now.plus(EMAIL_LINK_LIFETIME.minus(RESEND_COOLDOWN)))) return;
        sendVerificationLink(application, now);
    }

    @Transactional
    public void verifyEmail(String token, String password) {
        var application = applicationRepository.findByEmailVerificationTokenHash(hashToken(token))
                .orElseThrow(this::invalidEmailLink);
        Instant now = Instant.now();
        if (application.getStatus() != VendorApplicationStatus.PENDING
                || application.getEmailVerifiedAt() != null
                || !application.getEmailVerificationExpiresAt().isAfter(now)) {
            throw invalidEmailLink();
        }
        application.setPasswordHash(passwordEncoder.encode(password));
        application.setEmailVerifiedAt(now);
        application.setEmailVerificationTokenHash(null);
        application.setEmailVerificationExpiresAt(null);
        for (User admin : userRepository.findByRoleOrderByUsernameAsc(Role.ADMIN)) {
            notifications.notifyUser(admin.getId(), Destination.ADMIN_VENDOR_APPLICATIONS, application.getId(),
                    "New vendor application", "Open vendor applications to review the new submission.");
        }
    }

    private void sendVerificationLink(VendorApplication application, Instant now) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        application.setEmailVerificationTokenHash(hashToken(token));
        application.setEmailVerificationExpiresAt(now.plus(EMAIL_LINK_LIFETIME));
        events.publishEvent(new NotificationService.EmailRequested(application.getEmail(), "Verify your AICC vendor email",
                "Open the link to confirm your email and set the password for your vendor application. "
                        + "The link works once and expires in 24 hours. If you did not apply, ignore this email.",
                "/vendor-application/verify-email#token=" + token, true));
    }

    private BusinessException invalidEmailLink() {
        return new BusinessException("This email verification link is invalid or expired. Request a new link.", "INVALID_VENDOR_EMAIL_LINK");
    }

    private static String hashToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Lists applications, optionally restricted to one review status. */
    @Transactional(readOnly = true)
    public List<VendorApplication> list(VendorApplicationStatus status) {
        return status == null
                ? applicationRepository.findAllByOrderByCreatedAtDesc()
                : applicationRepository.findByStatusOrderByCreatedAtAsc(status);
    }

    /** Loads one application for review. */
    @Transactional(readOnly = true)
    public VendorApplication get(Long id) {
        return applicationRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Vendor application", id));
    }

    /** Creates the vendor login and vendor record together, after email verification and the in-person document check. */
    @Transactional
    public VendorApplication approve(Long id, String note, boolean documentsVerified, String adminUsername) {
        if (!documentsVerified) {
            throw new BusinessException(
                    "Confirm that you verified the applicant's documents in person before approving.",
                    "DOCUMENTS_NOT_VERIFIED");
        }
        VendorApplication application = lockPending(id);
        if (application.getEmailVerifiedAt() == null) {
            throw new BusinessException("The applicant must verify their email before approval.", "VENDOR_EMAIL_UNVERIFIED");
        }
        application.setDocumentsVerifiedAt(LocalDateTime.now());

        if (Boolean.TRUE.equals(userRepository.existsByEmail(application.getEmail()))) {
            throw new BusinessException(
                    "A user account with this email already exists", "EMAIL_TAKEN");
        }

        // The username was reserved at apply time, but a client could have registered it since.
        String username = application.getUsername();
        if (Boolean.TRUE.equals(userRepository.existsByUsername(username))) {
            username = uniqueUsernameFromEmail(application.getEmail());
        }

        User user = User.builder()
                .username(username)
                .email(application.getEmail())
                .passwordHash(application.getPasswordHash())
                .fullName(application.getContactPerson())
                .phone(application.getPhone())
                .role(Role.VENDOR)
                .faydaSandboxVerifiedAt(application.getFaydaSandboxVerifiedAt())
                .isActive(true)
                .build();
        userRepository.save(user);

        StringBuilder description = new StringBuilder(
                application.getDescription() == null ? "" : application.getDescription());
        if (application.getWebsite() != null) {
            description.append("\nWebsite: ").append(application.getWebsite());
        }
        if (application.getEstablishedYear() != null) {
            description.append("\nEstablished: ").append(application.getEstablishedYear());
        }

        Vendor vendor = Vendor.builder()
                .userId(user.getId())
                .companyName(application.getCompanyName())
                .serviceCategory(requireKnownCategory(application.getServiceCategory()))
                .description(description.toString())
                .phone(application.getPhone())
                .email(application.getEmail())
                .rating(0.0)
                .isActive(true)
                .build();
        vendor = vendorRepository.save(vendor);

        application.setUsername(username);
        application.setStatus(VendorApplicationStatus.APPROVED);
        application.setVendorId(vendor.getId());
        markReviewed(application, note, adminUsername);
        events.publishEvent(new NotificationService.EmailRequested(user.getEmail(), "Your vendor application was approved",
                "Your vendor account is ready. Your username is " + username
                        + ". Sign in with the password you chose when you verified your email.",
                "/login/vendor", true));

        log.info("Vendor application {} approved by {} -> vendor {} username {}",
                id, adminUsername, vendor.getId(), username);
        return applicationRepository.save(application);
    }

    /** Records a rejection under the application lock and informs the applicant. */
    @Transactional
    public VendorApplication reject(Long id, String note, String adminUsername) {
        VendorApplication application = lockPending(id);

        application.setStatus(VendorApplicationStatus.REJECTED);
        markReviewed(application, note, adminUsername);
        notifications.requestEmail(application.getEmail(), "Your vendor application was declined",
                "Contact the AICC team if you have questions about the decision.", null);

        log.info("Vendor application {} rejected by {}", id, adminUsername);
        return applicationRepository.save(application);
    }

    private VendorApplication lockPending(Long id) {
        VendorApplication application = applicationRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new EntityNotFoundException("Vendor application", id));
        if (application.getStatus() != VendorApplicationStatus.PENDING) {
            throw new BusinessException(
                    "This application has already been " + application.getStatus().name().toLowerCase(),
                    "APPLICATION_ALREADY_REVIEWED");
        }
        return application;
    }

    private void markReviewed(VendorApplication application, String note, String adminUsername) {
        application.setReviewNote(note == null || note.isBlank() ? null : note.trim());
        application.setReviewedAt(LocalDateTime.now());
        application.setReviewedBy(adminUsername == null ? null
                : userRepository.findByUsername(adminUsername).map(User::getId).orElse(null));
    }

    private String requireKnownCategory(String category) {
        String canonical = CategoryUtils.canonicalize(category);
        if (!CategoryUtils.isKnownCategory(canonical)) {
            throw new BusinessException("Unsupported vendor service category", "VENDOR_CATEGORY_MISMATCH");
        }
        return canonical;
    }

    private String uniqueUsernameFromEmail(String email) {
        int at = email.indexOf('@');
        String local = (at > 0 ? email.substring(0, at) : email).replaceAll("[^a-zA-Z0-9._-]", "");
        if (local.length() < 3) {
            local = "vendor";
        }
        if (local.length() > 40) {
            local = local.substring(0, 40);
        }
        String username = local;
        int n = 1;
        while (Boolean.TRUE.equals(userRepository.existsByUsername(username))
                || applicationRepository.existsByUsernameAndStatus(username, VendorApplicationStatus.PENDING)) {
            username = local + n++;
        }
        return username;
    }
}
