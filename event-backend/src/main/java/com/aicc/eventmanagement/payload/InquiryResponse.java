package com.aicc.eventmanagement.payload;

import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.enums.EventStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Inquiry details returned by the API, with readable proposal and preference data and a short event summary.
 */
@Data
@Slf4j
public class InquiryResponse {
    private Long id;
    private Long clientId;
    private CoordinatorAssignmentPayload.Person coordinator;
    private String clientName;
    private String eventType;
    private LocalDate eventDate;
    private LocalDate endDate;
    private Integer expectedAttendees;
    private String requirements;
    private Map<Long, String> preferredVendorNames;
    private Long preferredVenueId;
    private String preferredVenueName;
    private String tableSetup;
    private Integer requestedGuestsPerTable;
    private String requestedTableLayout;
    private String eventName;
    private String unmetNeeds;
    private String experience;
    private int proposalVersion;
    private List<String> requestedCategories;
    private List<String> categories;
    private EventStatus status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private EventSummary event;
    private ProposalResponse proposal;
    private List<Long> preferredVendorIds;

    private static final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    public static InquiryResponse from(Inquiry inquiry) {
        InquiryResponse response = new InquiryResponse();
        response.setId(inquiry.getId());
        response.setClientId(inquiry.getClientId());
        response.setCoordinator(CoordinatorAssignmentPayload.Person.from(inquiry.getCoordinator()));
        response.setClientName(inquiry.getClientName());
        response.setEventType(inquiry.getEventType());
        response.setEventDate(inquiry.getEventDate());
        response.setEndDate(inquiry.getEndDate());
        response.setExpectedAttendees(inquiry.getExpectedAttendees());
        response.setRequirements(inquiry.getRequirements());
        response.setPreferredVenueId(inquiry.getPreferredVenueId());
        response.setPreferredVenueName(inquiry.getPreferredVenueName());
        response.setTableSetup(inquiry.getTableSetup());
        response.setRequestedGuestsPerTable(inquiry.getRequestedGuestsPerTable());
        response.setRequestedTableLayout(inquiry.getRequestedTableLayout());
        response.setEventName(inquiry.getEventName());
        response.setUnmetNeeds(inquiry.getUnmetNeeds());
        response.setExperience(inquiry.getExperience());
        response.setProposalVersion(inquiry.getProposalVersion());
        response.setRequestedCategories(com.aicc.eventmanagement.util.CategoryUtils.split(inquiry.getRequestedCategories()));
        response.setCategories(com.aicc.eventmanagement.util.CategoryUtils.split(inquiry.getCategories()));
        response.setStatus(inquiry.getStatus());
        response.setCreatedAt(inquiry.getCreatedAt());
        response.setUpdatedAt(inquiry.getUpdatedAt());

        if (inquiry.getPreferredVendorIds() != null && !inquiry.getPreferredVendorIds().isBlank()) {
            try {
                if (inquiry.getPreferredVendorNames() != null) {
                    response.setPreferredVendorNames(objectMapper.readValue(inquiry.getPreferredVendorNames(), new TypeReference<Map<Long, String>>() {}));
                }
                response.setPreferredVendorIds(
                        objectMapper.readValue(inquiry.getPreferredVendorIds(), new TypeReference<List<Long>>() {})
                );
            } catch (Exception e) {
                log.warn("Failed to parse preferredVendorIds for inquiry {}: {}", inquiry.getId(), e.getMessage());
            }
        }

        if (inquiry.getProposal() != null && !inquiry.getProposal().isBlank()) {
            try {
                response.setProposal(parseProposal(inquiry.getProposal()));
            } catch (Exception e) {
                log.warn("Failed to parse proposal JSON for inquiry {}: {}", inquiry.getId(), e.getMessage());
            }
        }

        if (inquiry.getEvent() != null) {
            EventSummary summary = new EventSummary();
            summary.setId(inquiry.getEvent().getId());
            summary.setName(inquiry.getEvent().getName());
            summary.setStatus(inquiry.getEvent().getStatus());
            response.setEvent(summary);
        }
        return response;
    }

    private static ProposalResponse parseProposal(String proposalJson) throws JsonProcessingException {
        Map<String, Object> proposalMap = objectMapper.readValue(proposalJson, new TypeReference<>() {});
        if (proposalMap == null) {
            return null;
        }

        ProposalResponse proposal = new ProposalResponse();
        proposal.setProposalNumber((String) proposalMap.get("proposalNumber"));
        proposal.setEventName((String) proposalMap.get("eventName"));
        proposal.setEventType((String) proposalMap.get("eventType"));
        proposal.setTableSetup((String) proposalMap.get("tableSetup"));
        proposal.setEventDate(objectMapper.convertValue(proposalMap.get("eventDate"), LocalDate.class));
        proposal.setEndDate(objectMapper.convertValue(proposalMap.get("endDate"), LocalDate.class));
        if (proposalMap.get("expectedAttendees") instanceof Number guests) proposal.setExpectedAttendees(guests.intValue());
        proposal.setVenue((String) proposalMap.get("venue"));
        proposal.setVenueId(proposalMap.get("venueId") != null ? ((Number) proposalMap.get("venueId")).longValue() : null);
        proposal.setVenueDetails((String) proposalMap.get("venueDetails"));
        proposal.setPrice(proposalMap.get("price") != null ? ((Number) proposalMap.get("price")).intValue() : null);
        proposal.setTerms((String) proposalMap.get("terms"));
        proposal.setPricingTier((String) proposalMap.get("pricingTier"));

        if (proposalMap.containsKey("categories") && proposalMap.get("categories") != null) {
            Object rawCategories = proposalMap.get("categories");
            if (rawCategories instanceof List<?> list) {
                proposal.setCategories(list.stream().map(String::valueOf).toList());
            }
        }

        if (proposalMap.containsKey("vendorShortlist") && proposalMap.get("vendorShortlist") != null) {
            Object rawShortlist = proposalMap.get("vendorShortlist");
            // Handle both old format (Map<String, List<String>>) and new format (List of category objects)
            if (rawShortlist instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, List<String>> shortlist = (Map<String, List<String>>) rawShortlist;
                proposal.setVendorShortlist(shortlist);
            } else if (rawShortlist instanceof List) {
                // New enriched format: List of category objects with vendor details
                proposal.setVendorShortlist(rawShortlist);
            }
        }

        if (proposalMap.containsKey("sentDate") && proposalMap.get("sentDate") != null) {
            proposal.setSentDate(LocalDateTime.parse((String) proposalMap.get("sentDate")));
        }

        return proposal;
    }
}
