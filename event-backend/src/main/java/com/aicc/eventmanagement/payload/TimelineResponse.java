package com.aicc.eventmanagement.payload;

import lombok.Builder;
import lombok.Data;

/**
 * Milestone flags and venue label summarizing progress from inquiry submission to event confirmation.
 */
@Data
@Builder
public class TimelineResponse {
    private boolean inquirySubmitted;
    private boolean proposalSent;
    private boolean venueHeld;
    private boolean vendorsConfirmed;
    private boolean eventConfirmed;
    private String venueName;
}
