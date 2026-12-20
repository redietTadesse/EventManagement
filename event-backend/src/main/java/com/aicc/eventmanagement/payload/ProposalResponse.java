package com.aicc.eventmanagement.payload;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Proposal details parsed from the version saved on an inquiry.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProposalResponse {

    private String proposalNumber;
    private String eventName;
    private String eventType;
    private java.time.LocalDate eventDate;
    private java.time.LocalDate endDate;
    private Integer expectedAttendees;
    private String tableSetup;
    private String venue;
    private Long venueId;
    private String venueDetails;
    private Integer price;
    private String terms;
    private String pricingTier;
    private List<String> categories;
    private Object vendorShortlist; // Can be Map<String, List<String>> (old) or List<CategoryVendors> (new enriched)
    private LocalDateTime sentDate;
}