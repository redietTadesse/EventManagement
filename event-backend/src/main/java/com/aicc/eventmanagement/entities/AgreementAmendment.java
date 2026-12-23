package com.aicc.eventmanagement.entities;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Updated terms for an event that was already booked. The original signed agreement is never edited;
 * each date or venue change adds one of these records for both parties to sign.
 */
@Entity
@Table(name = "agreement_amendments")
@Getter
@Setter
public class AgreementAmendment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private Long inquiryId;
    @Column(nullable = false)
    private Long eventId;
    @Column(nullable = false)
    private int amendmentNumber;
    @Column(nullable = false, length = 20)
    private String changeType;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String previousTerms;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String termsSnapshot;
    @Column(nullable = false)
    private Instant createdAt;
    private String clientSignature;
    @Column(columnDefinition = "MEDIUMBLOB")
    private byte[] clientSignatureImage;
    private Instant clientSignedAt;
    private String coordinatorSignature;
    @Column(columnDefinition = "MEDIUMBLOB")
    private byte[] coordinatorSignatureImage;
    private Instant coordinatorSignedAt;
    private Long coordinatorSignedBy;
    private Instant supersededAt;

    public boolean isSigned() {
        return clientSignedAt != null && coordinatorSignedAt != null;
    }
}
