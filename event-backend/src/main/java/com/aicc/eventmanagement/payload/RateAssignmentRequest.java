package com.aicc.eventmanagement.payload;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * Vendor rating submitted for an assignment, constrained to the supported rating scale.
 */
@Data
public class RateAssignmentRequest {
    @NotNull
    @Min(1)
    @Max(5)
    private Integer rating;
    private String comment;
}