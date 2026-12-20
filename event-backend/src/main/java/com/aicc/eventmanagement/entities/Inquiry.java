package com.aicc.eventmanagement.entities;

import com.aicc.eventmanagement.enums.EventStatus;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A client event-planning request, its coordinator and proposal, and the event created from it if accepted.
 */
@Entity
@Table(name = "inquiries")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Inquiry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull(message = "Client ID is required")
    @Column(name = "client_id", nullable = false)
    private Long clientId;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @ManyToOne
    @JoinColumn(name = "coordinator_id")
    private User coordinator;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "coordinator_version", nullable = false)
    private long coordinatorVersion;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @OneToMany(mappedBy = "inquiry", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private java.util.List<CoordinatorAssignmentHistory> coordinatorHistory = new java.util.ArrayList<>();

    @NotBlank(message = "Client name is required")
    @Size(max = 100, message = "Client name must not exceed 100 characters")
    @Column(name = "client_name", nullable = false)
    private String clientName;

    @NotBlank(message = "Event type is required")
    @Size(max = 50, message = "Event type must not exceed 50 characters")
    @Column(name = "event_type", nullable = false)
    private String eventType;

    @NotNull(message = "Event date is required")
    @Future(message = "Event date must be in the future")
    @Column(name = "event_date", nullable = false)
    private LocalDate eventDate;

    @Column(name = "end_date")
    private LocalDate endDate;

    @NotNull(message = "Expected attendees is required")
    @Min(value = 1, message = "At least 1 attendee required")
    @Column(name = "expected_attendees", nullable = false)
    private Integer expectedAttendees;

    @Column(columnDefinition = "TEXT")
    private String requirements;

    @Column(columnDefinition = "TEXT")
    private String preferredVendorNames;
    private Long preferredVenueId;
    @Column(length = 255)
    private String preferredVenueName;

    @Column(name = "table_setup", length = 30)
    private String tableSetup;
    private Integer requestedGuestsPerTable;
    @Column(length = 30)
    private String requestedTableLayout;
    @Column(name = "event_name", length = 200)
    private String eventName;
    @Column(name = "unmet_needs", columnDefinition = "TEXT")
    private String unmetNeeds;
    private String experience;
    @Column(name = "proposal_version", nullable = false)
    private int proposalVersion;

    // FIXED: Only one declaration of requestedCategories
    @Column(name = "requested_categories", columnDefinition = "TEXT")
    private String requestedCategories;

    // FIXED: Only one declaration of categories
    @Column(name = "categories", columnDefinition = "TEXT")
    private String categories;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EventStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "proposal", columnDefinition = "JSON")
    private String proposal;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "preferred_vendor_ids", columnDefinition = "JSON")
    private String preferredVendorIds;

    @OneToOne(mappedBy = "inquiry", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private Event event;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
