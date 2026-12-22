package com.aicc.eventmanagement.entities;

import com.aicc.eventmanagement.enums.Role;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * An application account and role; changing the token version can invalidate older login tokens.
 */
@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false)
    private String username;

    @Column(unique = true, nullable = false)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    @Column(name = "full_name")
    private String fullName;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "saved_signing_name", length = 120)
    private String savedSigningName;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(columnDefinition = "MEDIUMBLOB")
    private byte[] savedSignatureImage;

    private String phone;
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name="google_subject",unique=true)
    private String googleSubject;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "fayda_sandbox_verified_at")
    private java.time.Instant faydaSandboxVerifiedAt;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "token_version", nullable = false)
    private long tokenVersion;

    // FIXED: Removed the duplicate column and the 'countByIsActive' typo
    @Column(name = "is_active")
    @Builder.Default
    private boolean isActive = true;

    /** When false, workflow notifications stay in the app only; security emails are still sent. */
    @Column(name = "email_notifications", nullable = false)
    @Builder.Default
    private boolean emailNotifications = true;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
    }
}
