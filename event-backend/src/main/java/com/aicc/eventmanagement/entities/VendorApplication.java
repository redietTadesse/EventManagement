package com.aicc.eventmanagement.entities;

import com.aicc.eventmanagement.enums.VendorApplicationStatus;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.time.LocalDateTime;

/**
 * A prospective vendor's application, kept for review until approval creates a vendor profile.
 */
@Entity
@Table(name = "vendor_applications")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class VendorApplication {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "company_name", nullable = false)
    private String companyName;

    @Column(name = "contact_person", nullable = false, length = 100)
    private String contactPerson;

    @Column(nullable = false, length = 100)
    private String email;

    @Column(nullable = false, length = 20)
    private String phone;

    @Column(name = "service_category", nullable = false, length = 100)
    private String serviceCategory;

    @Column(columnDefinition = "TEXT")
    private String description;

    private String website;

    @Column(name = "established_year")
    private Integer establishedYear;

    @Column(name = "fayda_sandbox_verified_at")
    private Instant faydaSandboxVerifiedAt;

    private Instant emailVerifiedAt;

    @JsonIgnore
    @Column(length = 64, unique = true)
    private String emailVerificationTokenHash;

    @JsonIgnore
    private Instant emailVerificationExpiresAt;

    @Column(nullable = false, length = 60)
    private String username;

    @JsonIgnore
    @Column(name = "password_hash")
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private VendorApplicationStatus status = VendorApplicationStatus.PENDING;

    @Column(name = "review_note", length = 500)
    private String reviewNote;

    @Column(name = "reviewed_by")
    private Long reviewedBy;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    /** When the approving administrator confirmed checking the applicant's documents in person. */
    @Column(name = "documents_verified_at")
    private LocalDateTime documentsVerifiedAt;

    @Column(name = "vendor_id")
    private Long vendorId;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
    }
}
