package com.aicc.eventmanagement.payload;

import com.aicc.eventmanagement.enums.IncidentType;

/**
 * Coordinator-submitted post-event report identifying its event, vendor, incident type, and notes.
 */
public record CoordinatorReportRequest(
        Long eventId,
        Long vendorId,
        IncidentType incidentType,
        String notes
) {}