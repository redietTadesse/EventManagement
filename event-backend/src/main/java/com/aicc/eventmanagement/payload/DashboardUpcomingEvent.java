package com.aicc.eventmanagement.payload;

import java.time.LocalDate;
import com.aicc.eventmanagement.enums.EventStatus;

/**
 * Compact dashboard projection of an upcoming event and its client and attendance details.
 */
public record DashboardUpcomingEvent(
        Long eventId,
        String eventName,
        EventStatus status,
        LocalDate eventDate,
        String clientName,
        String venue,
        Integer expectedAttendees
) {
}
