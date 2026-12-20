package com.aicc.eventmanagement.payload;

import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * Optional administrator note accompanying a vendor-application review.
 */
@Getter
@Setter
public class ReviewVendorApplicationRequest {

    @Size(max = 500)
    private String note;
}
