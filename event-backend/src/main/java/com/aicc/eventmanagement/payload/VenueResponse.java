package com.aicc.eventmanagement.payload;

import com.aicc.eventmanagement.entities.Venue;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Client-facing venue profile with pricing, capacity, and buffer settings.
 */
@Getter
@Builder
public class VenueResponse {

    private Long id;
    private String name;
    private String description;
    private String resources;
    private Integer capacity;
    private String layoutCapacities;
    private String location;
    private BigDecimal hourlyRate;
    private boolean active;
    private int setupBufferDays;
    private int teardownBufferDays;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static VenueResponse from(Venue venue) {
        return VenueResponse.builder()
                .id(venue.getId())
                .name(venue.getName())
                .description(venue.getDescription())
                .resources(venue.getResources())
                .capacity(venue.getCapacity())
                .layoutCapacities(venue.getLayoutCapacities())
                .location(venue.getLocation())
                .hourlyRate(venue.getHourlyRate())
                .active(venue.isActive())
                .setupBufferDays(venue.getSetupBufferDays())
                .teardownBufferDays(venue.getTeardownBufferDays())
                .createdAt(venue.getCreatedAt())
                .updatedAt(venue.getUpdatedAt())
                .build();
    }
}
