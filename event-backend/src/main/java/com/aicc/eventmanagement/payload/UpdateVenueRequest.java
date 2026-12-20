package com.aicc.eventmanagement.payload;

import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * Partial venue profile update, including availability and capacity settings.
 */
@Getter
@Setter
public class UpdateVenueRequest {

    @Size(max = 255)
    private String name;

    @Size(max = 4000)
    private String description;

    @Size(max = 4000)
    private String resources;

    @PositiveOrZero
    private Integer capacity;
    @Size(max=2000) private String layoutCapacities;

    @Size(max = 255)
    private String location;

    @PositiveOrZero
    private BigDecimal hourlyRate;

    @Min(0)
    private Integer setupBufferDays;

    @Min(0)
    private Integer teardownBufferDays;

    private Boolean active;
}
