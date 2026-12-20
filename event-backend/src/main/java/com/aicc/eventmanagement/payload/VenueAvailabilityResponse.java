package com.aicc.eventmanagement.payload;

import java.time.LocalDate;

/**
 * Availability result for one venue on one date.
 */
public record VenueAvailabilityResponse(Long venueId, LocalDate date, boolean available) {
}