package com.aicc.eventmanagement.entities;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/**
 * Stores the agreed terms and signatures for an inquiry, plus its receipt and payment review result.
 */
@Entity
@Table(name = "booking_agreements")
@Getter
@Setter
public class BookingAgreement {
    @Id
    private Long inquiryId;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String termsSnapshot;
    private String clientSignature;
    @Column(columnDefinition = "MEDIUMBLOB")
    private byte[] clientSignatureImage;
    private Instant clientSignedAt;
    private String coordinatorSignature;
    @Column(columnDefinition = "MEDIUMBLOB")
    private byte[] coordinatorSignatureImage;
    private Instant coordinatorSignedAt;
    private Long coordinatorSignedBy;
    @Basic(fetch = FetchType.LAZY)
    @Column(columnDefinition = "MEDIUMBLOB")
    private byte[] receipt;
    private String receiptType;
    @Column(length = 60)
    private String receiptSource;
    private Instant receiptUploadedAt;
    @Column(length = 1000)
    private String rejectionReason;
    private Long verifiedBy;
    private Instant verifiedAt;
}
