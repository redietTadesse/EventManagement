
package com.aicc.eventmanagement.payload;

import com.aicc.eventmanagement.entities.VendorAssignment;
import com.aicc.eventmanagement.enums.SelectionReason;
import com.aicc.eventmanagement.enums.VendorAssignmentStatus;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * API view of a vendor offer/assignment with event context and response data; decision snapshot is opt-in.
 */
@Data
@Builder
public class VendorAssignmentResponse {

    private Long id;
    private Long eventId;
    private CoordinatorAssignmentPayload.Person coordinator;
    private String eventName;
    private LocalDate eventDate;
    private LocalDate eventEndDate;
    private String tableSetup;
    private String eventVenue;
    private String eventClientName;
    private Integer expectedAttendees;
    private com.aicc.eventmanagement.enums.EventStatus eventStatus;

    private Long vendorId;
    private String vendorName;
    private String serviceCategory;

    private VendorAssignmentStatus status;
    private Double rankingScore;
    private SelectionReason selectionReason;

    private LocalDateTime expiresAt;
    private LocalDateTime assignedAt;
    private LocalDateTime respondedAt;
    private boolean reconfirmation;

    private String declineReason;
    private String serviceOrder;

    private Double vendorRating;
    private String vendorRatingComment;

    private String decisionSnapshot;

    public static VendorAssignmentResponse from(
            VendorAssignment assignment) {

        return from(assignment, false);
    }

    public static VendorAssignmentResponse from(
            VendorAssignment assignment,
            boolean includeDecisionSnapshot) {

        if (assignment == null) {
            return null;
        }

        var event = assignment.getEvent();
        var inquiry = event != null ? event.getInquiry() : null;

        return VendorAssignmentResponse.builder()
                .id(assignment.getId())

                .eventId(
                        event != null
                                ? event.getId()
                                : null
                )
                .eventEndDate(inquiry != null ? inquiry.getEndDate() : null)
                .tableSetup(inquiry != null ? inquiry.getTableSetup() : null)
                .eventVenue(event != null ? event.getVenue() : null)
                .eventStatus(event != null ? event.getStatus() : null)
                .eventClientName(inquiry != null ? inquiry.getClientName() : null)
                .expectedAttendees(inquiry != null ? inquiry.getExpectedAttendees() : null)

                .coordinator(
                        inquiry != null
                                && inquiry.getCoordinator() != null
                                ? CoordinatorAssignmentPayload.Person.from(
                                        inquiry.getCoordinator()
                                )
                                : null
                )

                .eventName(
                        event != null
                                ? event.getName()
                                : null
                )

                .eventDate(
                        inquiry != null
                                ? inquiry.getEventDate()
                                : null
                )

                .vendorId(
                        assignment.getVendor() != null
                                ? assignment.getVendor().getId()
                                : null
                )

                .vendorName(assignment.getVendorName())
                .serviceCategory(assignment.getServiceCategory())

                .status(assignment.getStatus())
                .rankingScore(assignment.getRankingScore())
                .selectionReason(assignment.getSelectionReason())

                .expiresAt(assignment.getExpiresAt())
                .assignedAt(assignment.getAssignedAt())
                .respondedAt(assignment.getRespondedAt())
                .reconfirmation(assignment.isReconfirmation())

                .declineReason(assignment.getDeclineReason())
                .serviceOrder(assignment.getServiceOrder())

                .vendorRating(assignment.getVendorRating())
                .vendorRatingComment(
                        assignment.getVendorRatingComment()
                )

                .decisionSnapshot(
                        includeDecisionSnapshot
                                ? assignment.getDecisionSnapshot()
                                : null
                )

                .build();
    }
}
