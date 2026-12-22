package com.aicc.eventmanagement.payload;

import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * Administrator note and in-person document confirmation for a vendor-application review.
 */
@Getter
@Setter
public class ReviewVendorApplicationRequest {

    @Size(max = 500)
    private String note;

    /** Required to approve: the administrator confirms the business documents were checked in person. */
    private Boolean documentsVerified;
}
