package com.aicc.eventmanagement.payload;

import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.Inquiry;
import lombok.Builder;
import com.aicc.eventmanagement.entities.VendorAssignment;

import java.util.List;

/**
 * Dashboard summary of events, vendor assignments, and proposals that currently need follow-up.
 */
@Builder
public record ActionRequiredResponse(
        List<EventResponse> needsCoordinatorEvents,
        List<VendorAssignmentResponse> openAssignments,
        List<InquiryResponse> staleProposals
) {
}
