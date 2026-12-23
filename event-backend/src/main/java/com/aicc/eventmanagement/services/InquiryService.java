package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.Venue;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.enums.VendorAssignmentStatus;
import com.aicc.eventmanagement.events.EventCreatedEvent;
import com.aicc.eventmanagement.events.InquiryCreatedEvent;
import com.aicc.eventmanagement.events.InquiryStatusChangedEvent;
import com.aicc.eventmanagement.events.ProposalChangeRequestedEvent;
import com.aicc.eventmanagement.events.WorkflowTransitionEvent;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.payload.ConversionPreviewResponse;
import com.aicc.eventmanagement.payload.ConvertToEventRequest;
import com.aicc.eventmanagement.payload.CreateInquiryRequest;
import com.aicc.eventmanagement.payload.SendProposalRequest;
import com.aicc.eventmanagement.payload.TimelineResponse;
import com.aicc.eventmanagement.payload.UpdateInquiryRequest;
import com.aicc.eventmanagement.payload.UpdateProposalRequest;
import com.aicc.eventmanagement.payload.VendorPreferenceRequest;
import com.aicc.eventmanagement.payload.VendorRecommendationResponse;
import com.aicc.eventmanagement.util.CategoryUtils;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.InquiryRepository;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import com.aicc.eventmanagement.repositories.VenueBookingRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Handles new inquiries, proposal decisions, and booking accepted inquiries as events. */
@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class InquiryService {

    private final InquiryRepository inquiryRepository;
    private final EventRepository eventRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final WorkflowEngine workflowEngine;
    private final VenueService venueService;
    private final VendorService vendorService;
    private final VendorRankingService rankingService;
    private final VendorEligibilityService vendorEligibilityService;
    private final VendorRatingService ratingService;
    private final VendorAssignmentRepository assignmentRepository;
    private final VendorRepository vendorRepository;
    private final ChecklistService checklistService;
    private final VenueBookingRepository venueBookingRepository;
    private final CoordinatorAssignmentService coordinatorAssignmentService;
    private final com.aicc.eventmanagement.repositories.ProposalRevisionRepository proposalRevisions;
    private final com.aicc.eventmanagement.repositories.BookingAgreementRepository bookingAgreements;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    private List<String> canonicalCategories(Collection<String> selected) {
        if (selected == null) return List.of();
        List<String> canonical = selected.stream()
                .filter(category -> category != null && !category.isBlank())
                .map(CategoryUtils::canonicalize)
                .distinct()
                .toList();
        List<String> unsupported = canonical.stream()
                .filter(category -> !CategoryUtils.isKnownCategory(category))
                .toList();
        if (!unsupported.isEmpty()) {
            throw new BusinessException("Unsupported event service category: " + String.join(", ", unsupported),
                    "INVALID_CATEGORY");
        }
        return canonical;
    }

    /** Validates requested venue and vendor fit, records preferences, and starts the inquiry lifecycle. */
    public Inquiry createInquiry(CreateInquiryRequest request) {
        validateInquiryDates(request.getEventDate(), request.getEndDate());
        requireInquiryCapacity(request.getExpectedAttendees(), request.getTableSetup());
        var fit = venueService.explainVenueFit(request.getEventDate(), request.getEndDate(),
                request.getExpectedAttendees(), null, request.getEventType(), request.getTableSetup());
        Long preferredVenueId = request.getPreferredVenueId();
        boolean held = preferredVenueId != null
                ? fit.stream().anyMatch(option -> preferredVenueId.equals(option.venueId()) && option.held())
                : fit.stream().noneMatch(option -> option.eligible()) && fit.stream().anyMatch(option -> option.active() && option.held());
        if (held) {
            throw new BusinessException("A venue hold overlaps the required booking dates. Choose another room or change your dates.", "VENUE_HELD");
        }
        List<String> unmet = new ArrayList<>();
        if (fit.stream().noneMatch(option -> option.eligible() &&
                LayoutCapacity.capacity(venueService.getById(option.venueId()), request.getTableSetup()) != null &&
                LayoutCapacity.capacity(venueService.getById(option.venueId()), request.getTableSetup()) >= request.getExpectedAttendees()))
            unmet.add("No suitable venue for the requested dates, attendance and seating setup");

        List<String> submitted = request.getRequestedCategories();
        List<String> requestedCategories = canonicalCategories(submitted);
        for (String category : CategoryUtils.externalVendorCategories(request.getEventType(), requestedCategories))
            if (rankingService.rank(category, request.getEventDate(), request.getEndDate(), Set.of(), request.getEventType()).isEmpty())
                unmet.add("No available vendor for " + category);

        Inquiry inquiry = workflowEngine.startInquiry(Inquiry.builder()
                .clientId(request.getClientId())
                .clientName(request.getClientName())
                .eventType(request.getEventType())
                .eventDate(request.getEventDate())
                .endDate(request.getEndDate())
                .expectedAttendees(request.getExpectedAttendees())
                .requirements(request.getRequirements())
                .tableSetup(request.getTableSetup())
                .eventName(request.getEventName() == null ? null : request.getEventName().strip())
                .unmetNeeds(unmet.isEmpty() ? null : String.join("; ", unmet))
                .requestedCategories(CategoryUtils.join(requestedCategories))
                .categories(CategoryUtils.join(requestedCategories))
                .build());

        if (request.getRequestedGuestsPerTable() != null) {
            var sizes = switch (String.valueOf(request.getTableSetup())) {
                case "BANQUET" -> Set.of(6, 8, 10);
                case "CABARET" -> Set.of(4, 5, 6);
                default -> Set.<Integer>of();
            };
            if (!sizes.contains(request.getRequestedGuestsPerTable())) {
                throw new BusinessException("Choose a table size offered for this seating arrangement.", "INVALID_TABLE_SIZE");
            }
            inquiry.setRequestedGuestsPerTable(request.getRequestedGuestsPerTable());
            inquiry.setRequestedTableLayout(request.getTableSetup());
        }
        setPreferredVenue(inquiry, request.getPreferredVenueId());
        setPreferredVendors(inquiry, request.getPreferredVendorIds(), requestedCategories);
        Inquiry saved = inquiryRepository.save(inquiry);
        log.info("Created inquiry with id: {} for client: {}", saved.getId(), saved.getClientName());

        eventPublisher.publishEvent(new InquiryCreatedEvent(this, saved));
        return saved;
    }

    public Inquiry getInquiryById(Long id) {
        return inquiryRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Inquiry", id));
    }

    public List<Inquiry> getAllInquiries() {
        return inquiryRepository.findAll();
    }

    public List<Inquiry> getInquiriesByStatus(EventStatus status) {
        return inquiryRepository.findByStatus(status);
    }

    public List<Inquiry> getInquiriesByClient(Long clientId) {
        return inquiryRepository.findByClientId(clientId);
    }

    public List<Inquiry> getInquiriesByClientAndStatus(Long clientId, EventStatus status) {
        return inquiryRepository.findByClientIdAndStatus(clientId, status);
    }

    public List<Inquiry> searchByEventType(String eventType) {
        return inquiryRepository.findByEventTypeContaining(eventType);
    }

    public List<Inquiry> searchByClientName(String clientName) {
        return inquiryRepository.findByClientNameContaining(clientName);
    }

    public List<Inquiry> searchByDateRange(LocalDate startDate, LocalDate endDate) {
        return inquiryRepository.findByEventDateBetween(startDate, endDate);
    }

    public List<Inquiry> searchByAttendeesRange(Integer minAttendees, Integer maxAttendees) {
        if (minAttendees != null && maxAttendees != null) {
            return inquiryRepository.findByExpectedAttendeesGreaterThanEqual(minAttendees).stream()
                    .filter(inquiry -> inquiry.getExpectedAttendees() <= maxAttendees)
                    .toList();
        } else if (minAttendees != null) {
            return inquiryRepository.findByExpectedAttendeesGreaterThanEqual(minAttendees);
        } else if (maxAttendees != null) {
            return inquiryRepository.findByExpectedAttendeesLessThanEqual(maxAttendees);
        }
        return getAllInquiries();
    }

    public List<Inquiry> advancedSearch(
            EventStatus status,
            Long clientId,
            String eventType,
            String clientName,
            LocalDate startDate,
            LocalDate endDate
    ) {
        return inquiryRepository.findByFilters(status, clientId, eventType, clientName, startDate, endDate);
    }

    /** Updates editable inquiry details while keeping accepted terms and availability consistent. */
    @Transactional
    public Inquiry updateInquiry(Long id, UpdateInquiryRequest request) {
        log.info("Updating inquiry {}", id);
        Inquiry inquiry = lockInquiry(id);
        if (inquiry.getStatus() == EventStatus.PROPOSAL_ACCEPTED || inquiry.getEvent() != null) {
            throw new BusinessException("Accepted inquiry details are locked. Use the event change workflow after booking.",
                    "ACCEPTED_TERMS_LOCKED");
        }

        if (request.getClientName() != null) inquiry.setClientName(request.getClientName());
        String eventType = request.getEventType() != null ? request.getEventType() : inquiry.getEventType();
        Integer attendees = request.getExpectedAttendees() != null
                ? request.getExpectedAttendees() : inquiry.getExpectedAttendees();
        LocalDate eventDate = request.getEventDate() != null
                ? request.getEventDate() : inquiry.getEventDate();
        if (request.getEventType() != null) inquiry.setEventType(request.getEventType());
        if (request.getEventDate() != null) {
            validateInquiryDates(eventDate, inquiry.getEndDate());
            ensureInquiryDatesAvailable(eventDate, inquiry.getEndDate(), attendees, eventType);
            inquiry.setEventDate(request.getEventDate());
        }
        if (request.getExpectedAttendees() != null) {
            requireInquiryCapacity(attendees, inquiry.getTableSetup());
            ensureInquiryDatesAvailable(eventDate, inquiry.getEndDate(), attendees, eventType);
            inquiry.setExpectedAttendees(request.getExpectedAttendees());
        }
        if (request.getRequirements() != null) inquiry.setRequirements(request.getRequirements());

        return inquiryRepository.save(inquiry);
    }

    @Transactional
    public void deleteInquiry(Long id) {
        log.info("Deleting inquiry {}", id);
        Inquiry inquiry = getInquiryById(id);
        if (inquiry.getEvent() != null) {
            throw new RuntimeException("Cannot delete inquiry with associated event. Delete the event first.");
        }
        inquiryRepository.delete(inquiry);
    }

    /** Applies a permitted lifecycle transition and publishes the corresponding workflow events. */
    @Transactional
    public Inquiry updateInquiryStatus(Long id, EventStatus newStatus, Role userRole) {
        if (newStatus == EventStatus.EVENT_CREATED) {
            throw new BusinessException("Verify the payment receipt to book this inquiry.", "BOOKING_AGREEMENT_REQUIRED");
        }
        Inquiry inquiry = getInquiryById(id);
        EventStatus oldStatus = inquiry.getStatus();

        workflowEngine.transition(inquiry, newStatus, userRole);
        Inquiry saved = inquiryRepository.save(inquiry);

        eventPublisher.publishEvent(new InquiryStatusChangedEvent(this, saved, oldStatus, newStatus));
        eventPublisher.publishEvent(new WorkflowTransitionEvent(this, oldStatus, newStatus, String.valueOf(id), userRole));

        log.info(" Inquiry {} status transitioned from {} to {} by {}", id, oldStatus, newStatus, userRole);
        return saved;
    }

    /** Creates checklist, venue, and vendor commitments before linking the accepted inquiry to its event. */
    @Transactional
    public Event convertToEvent(Long inquiryId, ConvertToEventRequest request) {
        Inquiry inquiry = lockInquiry(inquiryId);

        if (inquiry.getStatus() != EventStatus.PROPOSAL_ACCEPTED) {
            throw new BusinessException(String.format("Only accepted proposals can be converted to events. Current status: %s", inquiry.getStatus()), "INVALID_STATE");
        }

        if (inquiry.getEvent() != null) {
            throw new BusinessException("This inquiry already has an event associated.", "ALREADY_CONVERTED");
        }

        List<String> selectedCategories = request.getCategories() != null && !request.getCategories().isEmpty()
                ? request.getCategories()
                : resolveConversionCategories(inquiry);
        selectedCategories = canonicalCategories(selectedCategories);
        String resolvedCategories = CategoryUtils.join(
                CategoryUtils.externalVendorCategories(inquiry.getEventType(), selectedCategories));

        Event event = workflowEngine.startEvent(Event.builder()
                .inquiry(inquiry)
                .name(inquiry.getEventName() != null && !inquiry.getEventName().isBlank() ? inquiry.getEventName()
                        : request.getName() != null ? request.getName() : inquiry.getEventType() + " - " + inquiry.getClientName())
                .venue(request.getVenue())
                .venueId(request.getVenueId())
                .venueDetails(request.getVenueDetails())
                .requiredCategories(resolvedCategories)
                .build());

        Event savedEvent = eventRepository.save(event);
        List<com.aicc.eventmanagement.entities.Checklist> checklistItems =
                checklistService.generateMissingTemplateTasks(savedEvent.getId());

        // Book venue without catching the exception so that conflicts roll back the whole transaction.
        if (request.getVenueId() != null) {
            venueService.bookVenue(
                    request.getVenueId(),
                    savedEvent.getId(),
                    inquiry.getEventDate(),
                    inquiry.getEndDate()
            );
            log.info("Venue {} booked for event {} on {}", request.getVenueId(), savedEvent.getId(), inquiry.getEventDate());
        }

        vendorService.autoAssignForEvent(savedEvent);
        log.info("Auto-assignment completed for event {}", savedEvent.getId());

        workflowEngine.transition(inquiry, EventStatus.EVENT_CREATED, Role.COORDINATOR);
        inquiry.setEvent(savedEvent);
        inquiryRepository.save(inquiry);

        eventPublisher.publishEvent(new EventCreatedEvent(this, savedEvent));
        eventPublisher.publishEvent(new WorkflowTransitionEvent(this, EventStatus.PROPOSAL_ACCEPTED,
                EventStatus.EVENT_CREATED, String.valueOf(inquiryId), Role.COORDINATOR));

        log.info("Converted inquiry {} to event {} ({} checklist items)", inquiryId, savedEvent.getId(), checklistItems.size());
        return savedEvent;
    }

    /** Previews current venue fit and ranked sourcing options without creating an event or assignments. */
    @Transactional(readOnly = true)
    public ConversionPreviewResponse previewConversion(Long inquiryId) {
        Inquiry inquiry = getInquiryById(inquiryId);

        if (inquiry.getStatus() != EventStatus.PROPOSAL_ACCEPTED) {
            throw new BusinessException("Only accepted proposals can be previewed for conversion. Current status: " + inquiry.getStatus(), "INVALID_STATE");
        }
        if (inquiry.getEvent() != null) {
            throw new BusinessException("This inquiry already has an event associated.", "ALREADY_CONVERTED");
        }

        List<String> requiredCategories = resolvePreviewCategories(inquiry);
        LocalDate eventDate = inquiry.getEventDate();
        ConversionPreviewResponse.VenuePreview venuePreview = buildVenuePreview(inquiry, eventDate);

        List<ConversionPreviewResponse.CategoryPreview> categoryPreviews = new ArrayList<>();
        for (String category : requiredCategories) {
            VendorRankingService.DecisionPreview decision = rankingService.preview(
                    category, eventDate, inquiry.getEndDate(), inquiry.getEventType());
            List<ConversionPreviewResponse.VendorCandidate> candidates = new ArrayList<>();
            for (int i = 0; i < Math.min(3, decision.eligible().size()); i++) {
                VendorRankingService.Ranked r = decision.eligible().get(i);
                var v = r.vendor();
                boolean hasDeclined = hasRecentDecline(v.getId(), category);
                long load = assignmentRepository.countActiveAndPendingByVendor(v.getId());

                candidates.add(ConversionPreviewResponse.VendorCandidate.builder()
                        .vendorId(v.getId())
                        .companyName(v.getCompanyName())
                        .rating(r.rating())
                        .currentLoad(load)
                        .score(r.score())
                        .qualityScore(r.qualityScore())
                        .workloadScore(r.workloadScore())
                        .rotationScore(r.rotationScore())
                        .rank(i + 1)
                        .hasRecentDecline(hasDeclined)
                        .build());
            }
            List<ConversionPreviewResponse.ExcludedCandidate> excluded = decision.excluded().stream()
                    .map(candidate -> ConversionPreviewResponse.ExcludedCandidate.builder()
                            .vendorId(candidate.vendorId())
                            .companyName(candidate.vendorName())
                            .reason(candidate.reason())
                            .build())
                    .toList();

            String warning = null;
            if (candidates.isEmpty()) {
                warning = "No eligible vendors available for this category on " + eventDate;
            } else if (candidates.get(0).isHasRecentDecline()) {
                warning = "Top-ranked vendor has declined a similar offer in the last 30 days";
            }

            categoryPreviews.add(ConversionPreviewResponse.CategoryPreview.builder()
                    .category(category)
                    .candidates(candidates)
                    .excludedCandidates(excluded)
                    .warning(warning)
                    .build());
        }

        return ConversionPreviewResponse.builder()
                .inquiryId(inquiryId)
                .eventType(inquiry.getEventType())
                .eventDate(eventDate)
                .expectedAttendees(inquiry.getExpectedAttendees())
                .requiredCategories(requiredCategories)
                .venue(venuePreview)
                .categories(categoryPreviews)
                .timelineEstimate("Vendors typically respond within 2 days. Event should reach Confirmed within 5 days if all vendors accept.")
                .build();
    }

    private List<String> resolvePreviewCategories(Inquiry inquiry) {
        return CategoryUtils.externalVendorCategories(inquiry.getEventType(), resolveConversionCategories(inquiry));
    }

    private List<String> resolveProposalCategories(Inquiry inquiry, List<String> selection) {
        if (selection != null) {
            return canonicalCategories(selection);
        }
        List<String> stored = CategoryUtils.split(inquiry.getCategories());
        if (!stored.isEmpty() || "[]".equals(inquiry.getCategories())) return stored;
        return CategoryUtils.split(inquiry.getRequestedCategories());
    }

    private List<String> resolveConversionCategories(Inquiry inquiry) {
        return resolveProposalCategories(inquiry, null);
    }

    private void validateInquiryDates(LocalDate startDate, LocalDate endDate) {
        if (startDate == null || startDate.isBefore(LocalDate.now())) {
            throw new BusinessException("Event date cannot be in the past", "INVALID_DATE");
        }
        if (endDate != null && endDate.isBefore(startDate)) {
            throw new BusinessException("End date cannot be before event date", "INVALID_DATE_RANGE");
        }
    }

    private void requireInquiryCapacity(int attendees, String setup) {
        var maximum = venueService.getAll().stream()
                .filter(venue -> venue.isActive())
                .map(venue -> {
                    Integer seats = LayoutCapacity.capacity(venue, setup);
                    // An unconfigured layout may still fit within the venue's overall limit.
                    return seats != null ? seats : venue.getCapacity();
                })
                .filter(java.util.Objects::nonNull)
                .mapToInt(Integer::intValue)
                .max();
        if (maximum.isPresent() && attendees > maximum.getAsInt()) {
            throw new BusinessException(
                    "No active venue can accommodate %,d guests for the requested seating. The limit is %,d. Reduce the guest count or choose a different seating setup."
                            .formatted(attendees, maximum.getAsInt()),
                    "INQUIRY_CAPACITY_EXCEEDED");
        }
    }

    private void ensureInquiryDatesAvailable(
            LocalDate startDate, LocalDate endDate, Integer attendees, String eventType) {
        LocalDate actualEnd = endDate == null ? startDate : endDate;
        // An empty venue catalog is an unconfigured environment, not evidence that
        // the requested dates are unavailable. Once venues exist, availability is
        // enforced against the same buffered range used for booking.
        if (venueService.getAll().isEmpty()) return;
        if (venueService.getAvailableVenues(startDate, actualEnd, attendees, eventType).isEmpty()) {
            throw new BusinessException(
                    "No suitable venue is available for the selected dates and attendance",
                    "VENUE_UNAVAILABLE");
        }
    }

    private ConversionPreviewResponse.VenuePreview buildVenuePreview(Inquiry inquiry, LocalDate eventDate) {
        if (inquiry.getProposal() == null || inquiry.getProposal().isBlank()) {
            return ConversionPreviewResponse.VenuePreview.builder().available(false).message("No proposal attached to this inquiry").build();
        }
        try {
            Map<String, Object> proposal = objectMapper.readValue(inquiry.getProposal(), new TypeReference<>() {});
            Long venueId = proposal.get("venueId") != null ? ((Number) proposal.get("venueId")).longValue() : null;
            String venueName = (String) proposal.get("venue");

            if (venueId == null) {
                String message = "No specific venue selected in proposal";
                return ConversionPreviewResponse.VenuePreview.builder().venueName(venueName).available(false)
                        .message(message).explanation(List.of(message)).build();
            }

            Venue venue = venueService.getById(venueId);
            LocalDate endDate = inquiry.getEndDate() != null ? inquiry.getEndDate() : eventDate;
            var fit = venueService.explainVenueFit(eventDate, endDate,
                            inquiry.getExpectedAttendees(), null, inquiry.getEventType()).stream()
                    .filter(option -> option.venueId().equals(venueId))
                    .findFirst()
                    .orElse(null);
            boolean available = fit != null && fit.eligible();
            List<String> explanation = fit != null ? fit.explanation()
                    : List.of("Venue is no longer present in the configured venue list.");
            String message = available ? "Eligible for the event date and attendance"
                    : String.join(" ", explanation);

            return ConversionPreviewResponse.VenuePreview.builder()
                    .venueId(venueId)
                    .venueName(venue.getName() != null ? venue.getName() : venueName)
                    .capacity(venue.getCapacity())
                    .available(available)
                    .message(message)
                    .explanation(explanation)
                    .build();
        } catch (Exception e) {
            log.warn("Failed to build venue preview for inquiry {}: {}", inquiry.getId(), e.getMessage());
            return ConversionPreviewResponse.VenuePreview.builder().available(false).message("Could not parse proposal venue details").build();
        }
    }

    private boolean hasRecentDecline(Long vendorId, String category) {
        return assignmentRepository.existsRecentDeclineByVendorAndCategory(vendorId, category, LocalDateTime.now().minusDays(30));
    }

    @Transactional
    public Inquiry sendProposal(Long id, SendProposalRequest request, Role userRole) {
        return sendProposal(id, request, userRole, null);
    }

    /** Saves the first proposal and advances the inquiry from submitted to proposal sent. */
    @Transactional
    public Inquiry sendProposal(Long id, SendProposalRequest request, Role userRole, String username) {
        Inquiry inquiry = username == null ? getInquiryById(id) : coordinatorAssignmentService.pickUpForProposal(id, username);
        if (inquiry.getStatus() != EventStatus.INQUIRY_SUBMITTED) {
            throw new BusinessException(String.format("Cannot send proposal. Inquiry status is: %s (expected: INQUIRY_SUBMITTED)", inquiry.getStatus()), "INVALID_STATE");
        }

        if(request.getEventName()!=null)inquiry.setEventName(request.getEventName().strip());
        if(request.getEventDate()!=null)inquiry.setEventDate(request.getEventDate());
        if(request.getEndDate()!=null)inquiry.setEndDate(request.getEndDate());
        if(request.getExpectedAttendees()!=null)inquiry.setExpectedAttendees(request.getExpectedAttendees());
        if(request.getTableSetup()!=null)inquiry.setTableSetup(request.getTableSetup());
        List<String> categories = resolveProposalCategories(inquiry, request.getCategories());
        validateProposalAvailability(inquiry, request.getVenueId(), categories, request.getVendorShortlist(), null);
        String proposalJson = buildProposalJsonInternal(request.getVenue(), request.getVenueId(), request.getVenueDetails(),
                request.getPrice(), request.getTerms(), categories, request.getPricingTier(),
                request.getVendorShortlist(), inquiry);
        inquiry.setCategories(CategoryUtils.join(categories));
        inquiry.setProposal(proposalJson);
        workflowEngine.transition(inquiry, EventStatus.PROPOSAL_SENT, userRole);
        inquiry.setProposalVersion(inquiry.getProposalVersion() + 1);

        Inquiry saved = inquiryRepository.save(inquiry);

        eventPublisher.publishEvent(new InquiryStatusChangedEvent(this, saved, EventStatus.INQUIRY_SUBMITTED, EventStatus.PROPOSAL_SENT));
        eventPublisher.publishEvent(new WorkflowTransitionEvent(this, EventStatus.INQUIRY_SUBMITTED,
                EventStatus.PROPOSAL_SENT, String.valueOf(id), userRole));

        return saved;
    }

    @Transactional
    public Inquiry acceptProposal(Long id, Role userRole) {
        return acceptProposal(id, null, userRole);
    }

    @Transactional
    public Inquiry acceptProposal(Long id, List<String> finalCategories, Role userRole) {
        return acceptProposal(id, finalCategories, userRole, null);
    }

    /** Records the client's decision on the current proposal and sends transition notices. */
    @Transactional
    public Inquiry acceptProposal(Long id, List<String> finalCategories, Role userRole, Integer version) {
        Inquiry inquiry = lockInquiry(id);
        if(version!=null && version!=inquiry.getProposalVersion())throw new BusinessException("This proposal changed. Refresh and review the latest version.","STALE_PROPOSAL");

        if (finalCategories != null) {
            inquiry.setCategories(CategoryUtils.join(canonicalCategories(finalCategories)));
        }

        workflowEngine.transition(inquiry, EventStatus.PROPOSAL_ACCEPTED, userRole);
        Inquiry saved = inquiryRepository.save(inquiry);

        eventPublisher.publishEvent(new WorkflowTransitionEvent(this, EventStatus.PROPOSAL_SENT,
                EventStatus.PROPOSAL_ACCEPTED, String.valueOf(id), userRole));
        eventPublisher.publishEvent(new InquiryStatusChangedEvent(this, saved, EventStatus.PROPOSAL_SENT, EventStatus.PROPOSAL_ACCEPTED));

        return saved;
    }

    @Transactional
    public Inquiry requestProposalChanges(Long id, String feedback, Role userRole) {
        if (userRole != Role.CLIENT) {
            throw new SecurityException("Only the client can request proposal changes");
        }
        Inquiry inquiry = getInquiryById(id);
        if (inquiry.getStatus() != EventStatus.PROPOSAL_SENT) {
            throw new BusinessException("Change requests are only allowed while a proposal is pending", "INVALID_STATE");
        }
        if (feedback == null || feedback.isBlank()) {
            throw new BusinessException("Change request feedback is required", "INVALID_FEEDBACK");
        }
        String normalizedFeedback = feedback.trim();
        if (normalizedFeedback.length() > 2000) {
            throw new BusinessException("Change request feedback cannot exceed 2000 characters", "INVALID_FEEDBACK");
        }

        String existingRequirements = inquiry.getRequirements();
        inquiry.setRequirements((existingRequirements == null || existingRequirements.isBlank()
                ? "" : existingRequirements + "\n")
                + "Proposal change requested on " + LocalDateTime.now() + ": " + normalizedFeedback);
        Inquiry saved = inquiryRepository.save(inquiry);
        eventPublisher.publishEvent(new ProposalChangeRequestedEvent(this, saved));
        log.info("Client requested proposal changes for inquiry {}", id);
        return saved;
    }

    @Transactional
    public Inquiry rejectProposal(Long id, Role userRole) {
        Inquiry inquiry = getInquiryById(id);
        workflowEngine.transition(inquiry, EventStatus.PROPOSAL_REJECTED, userRole);
        Inquiry saved = inquiryRepository.save(inquiry);
        eventPublisher.publishEvent(new WorkflowTransitionEvent(this, EventStatus.PROPOSAL_SENT,
                EventStatus.PROPOSAL_REJECTED, String.valueOf(id), userRole));
        eventPublisher.publishEvent(new InquiryStatusChangedEvent(this, saved, EventStatus.PROPOSAL_SENT, EventStatus.PROPOSAL_REJECTED));
        return saved;
    }

    /** Revises an unbooked proposal, saves the old copy, and releases holds for old terms. */
    @Transactional
    public Inquiry updateProposal(Long id, UpdateProposalRequest request, Role userRole) {
        Inquiry inquiry = lockInquiry(id);
        if (inquiry.getEvent() != null || (inquiry.getStatus() != EventStatus.PROPOSAL_SENT && inquiry.getStatus() != EventStatus.PROPOSAL_ACCEPTED)) {
            throw new BusinessException("Only an unbooked proposal can be revised.", "INVALID_STATE");
        }

        if (request.getExpectedVersion() != null && request.getExpectedVersion() != inquiry.getProposalVersion())
            throw new BusinessException("This proposal changed. Refresh before editing.", "STALE_PROPOSAL");

        var agreement = bookingAgreements.findById(id).orElse(null);
        if (agreement != null && (agreement.getClientSignedAt() != null || agreement.getCoordinatorSignedAt() != null)
                && !request.isConfirmAgreementReset()) {
            throw new BusinessException("Confirm that sending this revision releases any venue hold and requires both parties to sign again.",
                    "AGREEMENT_RESET_CONFIRMATION_REQUIRED");
        }

        if (request.getEventDate() != null) inquiry.setEventDate(request.getEventDate());
        if (request.getEndDate() != null) inquiry.setEndDate(request.getEndDate());
        if (request.getExpectedAttendees() != null) inquiry.setExpectedAttendees(request.getExpectedAttendees());
        if (request.getTableSetup() != null) inquiry.setTableSetup(request.getTableSetup());
        if (request.getEventName() != null) inquiry.setEventName(request.getEventName().strip());
        List<String> categories = resolveProposalCategories(inquiry, request.getCategories());
        validateProposalAvailability(inquiry, request.getVenueId(), categories, request.getVendorShortlist(), id);

        var revision = new com.aicc.eventmanagement.entities.ProposalRevision();
        revision.setInquiryId(id); revision.setRevisionNumber(inquiry.getProposalVersion());
        revision.setProposalJson(inquiry.getProposal() == null ? "null" : inquiry.getProposal()); revision.setCreatedAt(LocalDateTime.now());
        if (agreement != null) {
            if (agreement.getVerifiedAt() != null) throw new BusinessException("Use the event change process for a booked event.", "ALREADY_BOOKED");
            try { revision.setAgreementArchive(objectMapper.writeValueAsString(agreement)); }
            catch (Exception ex) { throw new IllegalStateException("Could not preserve the previous agreement", ex); }
            venueService.releaseContractHolds(id);
            bookingAgreements.delete(agreement); bookingAgreements.flush();
        }
        proposalRevisions.save(revision);
        if (inquiry.getStatus() == EventStatus.PROPOSAL_ACCEPTED) {
            workflowEngine.transition(inquiry, EventStatus.PROPOSAL_SENT, userRole);
            eventPublisher.publishEvent(new WorkflowTransitionEvent(this, EventStatus.PROPOSAL_ACCEPTED,
                    EventStatus.PROPOSAL_SENT, String.valueOf(id), userRole));
        }
        inquiry.setProposalVersion(inquiry.getProposalVersion() + 1);

        String proposalJson = buildProposalJsonInternal(request.getVenue(), request.getVenueId(), request.getVenueDetails(),
                request.getPrice(), request.getTerms(), categories, request.getPricingTier(),
                request.getVendorShortlist(), inquiry);

        inquiry.setCategories(CategoryUtils.join(categories));
        inquiry.setProposal(proposalJson);

        Inquiry saved = inquiryRepository.save(inquiry);

        eventPublisher.publishEvent(new InquiryStatusChangedEvent(this, saved, EventStatus.PROPOSAL_SENT, EventStatus.PROPOSAL_SENT));

        log.info("Updated proposal for inquiry {} by {}", id, userRole);
        return saved;
    }

    private void validateProposalAvailability(Inquiry inquiry, Long venueId, List<String> categories,
                                              Map<String, List<Long>> shortlist, Long ownHoldInquiryId) {
        LocalDate start = inquiry.getEventDate();
        LocalDate end = inquiry.getEndDate();
        validateInquiryDates(start, end);
        venueService.requireAvailableForProposal(venueId, start, end, inquiry.getExpectedAttendees(),
                inquiry.getEventType(), inquiry.getTableSetup(), ownHoldInquiryId);
        if (shortlist == null || shortlist.isEmpty()) return;

        List<String> externalCategories = CategoryUtils.externalVendorCategories(inquiry.getEventType(), categories);
        List<String> conflicts = new ArrayList<>();
        for (var entry : shortlist.entrySet()) {
            String category = CategoryUtils.canonicalize(entry.getKey());
            if (!externalCategories.contains(category) || entry.getValue() == null) continue;
            for (Long vendorId : entry.getValue().stream().distinct().toList()) {
                var vendor = vendorId == null ? null : vendorRepository.findById(vendorId).orElse(null);
                var eligibility = vendorEligibilityService.evaluate(vendor, category, start, end,
                        null, inquiry.getEventType(), Set.of());
                if (!eligibility.eligible()) {
                    String name = vendor == null ? "Vendor #" + vendorId : vendor.getCompanyName();
                    conflicts.add(name + " (" + category + "): " + eligibility.reason());
                }
            }
        }
        if (!conflicts.isEmpty()) {
            throw new BusinessException("Review the vendor shortlist before sending. " + String.join(". ", conflicts),
                    "PROPOSAL_VENDOR_UNAVAILABLE");
        }
    }

    /** Returns the top eligible vendor choices for each service category on an inquiry. */
    public VendorRecommendationResponse getRecommendedVendors(Long inquiryId) {
        Inquiry inquiry = getInquiryById(inquiryId);
        List<String> categories = resolvePreviewCategories(inquiry);
        if (categories.isEmpty()) throw new BusinessException("No categories defined for this inquiry", "NO_CATEGORIES");

        List<VendorRecommendationResponse.CategoryRecommendation> categoryResults = new ArrayList<>();
        for (String category : categories) {
            List<VendorRankingService.Ranked> ranked = rankingService.rank(
                    category, inquiry.getEventDate(), inquiry.getEndDate(), Set.of(), inquiry.getEventType());
            List<VendorRecommendationResponse.VendorOption> options = ranked.stream()
                    .limit(5)
                    .map(r -> VendorRecommendationResponse.VendorOption.builder()
                            .vendorId(r.vendor().getId())
                            .companyName(r.vendor().getCompanyName())
                            .serviceCategory(r.vendor().getServiceCategory())
                            .description(r.vendor().getDescription())
                            .rating(r.rating())
                            .availableOnEventDate(true)
                            .score(r.score())
                            .reason(buildReason(r))
                            .build())
                    .toList();

            categoryResults.add(VendorRecommendationResponse.CategoryRecommendation.builder().category(category).options(options).build());
        }

        return VendorRecommendationResponse.builder().categories(categoryResults).build();
    }

    private String buildReason(VendorRankingService.Ranked ranked) {
        if (ranked.rating() >= 4) return "Highly rated";
        if (ranked.score() > 100) return "Currently available and top-ranked";
        return "Available on your event date";
    }

    private void setPreferredVenue(Inquiry inquiry, Long venueId) {
        Venue venue = venueId == null ? null : venueService.getById(venueId);
        if (venue != null && !venue.isActive()) {
            throw new BusinessException("This venue is no longer active. Choose another venue or leave the preference open.", "INACTIVE_VENUE");
        }
        inquiry.setPreferredVenueId(venueId);
        inquiry.setPreferredVenueName(venue == null ? null : venue.getName());
    }

    private void setPreferredVendors(Inquiry inquiry, List<Long> ids, List<String> categories) {
        if (ids == null || ids.isEmpty()) {
            inquiry.setPreferredVendorIds(null);
            inquiry.setPreferredVendorNames(null);
            return;
        }
        List<Long> unique = ids.stream().distinct().toList();
        var candidates = vendorRepository.findAllById(unique);
        var external = CategoryUtils.externalVendorCategories(inquiry.getEventType(), categories);
        if (candidates.size() != unique.size() || candidates.stream().anyMatch(vendor ->
                !vendor.isActive() || !external.contains(CategoryUtils.canonicalize(vendor.getServiceCategory())))) {
            throw new BusinessException("Choose active vendors for the external services on this inquiry.", "INVALID_VENDOR_PREFERENCE");
        }
        try {
            Map<Long, String> names = new LinkedHashMap<>();
            candidates.forEach(v -> names.put(v.getId(), v.getCompanyName()));
            inquiry.setPreferredVendorIds(objectMapper.writeValueAsString(unique));
            inquiry.setPreferredVendorNames(objectMapper.writeValueAsString(names));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not record vendor choices", e);
        }
    }

    /** Updates venue and vendor preferences while the inquiry is still open for proposal decisions. */
    public Inquiry updatePreferences(Long id, Long venueId, List<Long> vendorIds) {
        Inquiry inquiry = inquiryForPreferences(id);
        setPreferredVenue(inquiry, venueId);
        setPreferredVendors(inquiry, vendorIds, resolvePreviewCategories(inquiry));
        return inquiryRepository.save(inquiry);
    }

    private Inquiry inquiryForPreferences(Long id) {
        Inquiry inquiry = inquiryRepository.findForCoordinatorUpdate(id)
                .orElseThrow(() -> new EntityNotFoundException("Inquiry", id));
        if (inquiry.getStatus() != EventStatus.PROPOSAL_SENT && inquiry.getStatus() != EventStatus.INQUIRY_SUBMITTED) {
            throw new BusinessException("Preferences can be changed until the proposal decision.", "INVALID_STATE");
        }
        return inquiry;
    }

    /** Records a client's vendor selections after validating category and vendor activity. */
    @Transactional
    public Inquiry recordVendorPreference(Long inquiryId, VendorPreferenceRequest request, Role userRole) {
        Inquiry inquiry = inquiryForPreferences(inquiryId);
        if (userRole != Role.CLIENT && userRole != Role.ADMIN) {
            throw new BusinessException("Only the client can express a vendor preference", "ACCESS_DENIED");
        }
        setPreferredVendors(inquiry, request.getVendorIds(), resolvePreviewCategories(inquiry));

        Inquiry saved = inquiryRepository.save(inquiry);
        log.info("Client recorded preference for inquiry {}: vendors={}", inquiryId, request.getVendorIds());
        return saved;
    }

    private String buildProposalJsonInternal(String venue, Long venueId, String venueDetails, Integer price,
                                             String terms, List<String> categories, String pricingTier,
                                             Map<String, List<Long>> vendorShortlist, Inquiry inquiry) {
        try {
            Map<String, Object> proposal = new LinkedHashMap<>();
            proposal.put("proposalNumber", String.format("AICC-P-%d-%03d", LocalDate.now().getYear(), inquiry.getId()));
            proposal.put("eventName", inquiry.getEventName());
            proposal.put("tableSetup", inquiry.getTableSetup());
            proposal.put("endDate", inquiry.getEndDate());
            proposal.put("sentDate", LocalDateTime.now().toString());
            proposal.put("expiryDate", LocalDateTime.now().plusDays(7).toString());
            proposal.put("venue", venue);
            proposal.put("venueId", venueId);
            proposal.put("venueDetails", venueDetails);
            proposal.put("price", price);
            proposal.put("terms", terms);
            proposal.put("categories", categories);
            proposal.put("pricingTier", pricingTier != null ? pricingTier : "standard");

            // Enrich vendor shortlist with vendor details
            List<Map<String, Object>> enrichedShortlist = new ArrayList<>();
            if (vendorShortlist != null && !vendorShortlist.isEmpty()) {
                for (Map.Entry<String, List<Long>> entry : vendorShortlist.entrySet()) {
                    Map<String, Object> catMap = new LinkedHashMap<>();
                    catMap.put("category", entry.getKey());

                    List<Map<String, Object>> vendorsForCat = new ArrayList<>();
                    for (Long vendorId : entry.getValue()) {
                        vendorRepository.findById(vendorId).ifPresent(v -> {
                            Map<String, Object> vMap = new LinkedHashMap<>();
                            vMap.put("id", v.getId());
                            vMap.put("companyName", v.getCompanyName());
                            vMap.put("rating", ratingService.calculateVendorRating(v));
                            vMap.put("description", v.getDescription());
                            vendorsForCat.add(vMap);
                        });
                    }
                    catMap.put("vendors", vendorsForCat);
                    enrichedShortlist.add(catMap);
                }
            }
            proposal.put("vendorShortlist", enrichedShortlist);

            proposal.put("clientName", inquiry.getClientName());
            proposal.put("eventType", inquiry.getEventType());
            proposal.put("eventDate", inquiry.getEventDate().toString());
            proposal.put("expectedAttendees", inquiry.getExpectedAttendees());
            return objectMapper.writeValueAsString(proposal);
        } catch (Exception e) {
            log.error("Failed to build proposal JSON", e);
            throw new RuntimeException("Failed to create proposal", e);
        }
    }

    private Inquiry lockInquiry(Long id) {
        return inquiryRepository.findForCoordinatorUpdate(id)
                .orElseThrow(() -> new EntityNotFoundException("Inquiry", id));
    }

    /** Derives milestone completion from proposal, venue booking, vendor assignments, and event status. */
    @Transactional(readOnly = true)
    public TimelineResponse getTimeline(Long inquiryId) {
        Inquiry inquiry = getInquiryById(inquiryId);

        String proposal = inquiry.getProposal();
        boolean hasProposal = proposal != null && !proposal.isBlank() && !"null".equals(proposal.trim());
        boolean venueBooked = false;

        boolean isConfirmed = false;
        boolean allVendorsAccepted = false;
        String venueName = null;

        Event event = inquiry.getEvent();
        if (event != null && event.getStatus() != EventStatus.CANCELLED) {
            LocalDate startDate = inquiry.getEventDate();
            LocalDate endDate = inquiry.getEndDate() == null ? startDate : inquiry.getEndDate();
            if (event.getVenueId() != null && startDate != null && !endDate.isBefore(startDate)) {
                long eventDays = ChronoUnit.DAYS.between(startDate, endDate) + 1;
                venueBooked = venueBookingRepository.countEventBookingsInRange(
                        event.getId(), event.getVenueId(), startDate, endDate) == eventDays;
            }
            if (venueBooked) {
                venueName = event.getVenue();
            }

            if (event.getStatus() == EventStatus.CONFIRMED || event.getStatus() == EventStatus.COMPLETED) {
                isConfirmed = true;
            }

            List<com.aicc.eventmanagement.entities.VendorAssignment> assignments = assignmentRepository.findByEventId(event.getId());
            List<String> requiredCats = CategoryUtils.split(event.getRequiredCategories());

            if (!requiredCats.isEmpty()) {
                allVendorsAccepted = requiredCats.stream().allMatch(cat ->
                    assignments.stream().anyMatch(a -> a.getServiceCategory().equals(cat) &&
                        (a.getStatus() == VendorAssignmentStatus.ACCEPTED || a.getStatus() == VendorAssignmentStatus.COMPLETED))
                );
            }
        }

        return TimelineResponse.builder()
                .inquirySubmitted(true)
                .proposalSent(hasProposal)
                .venueHeld(venueBooked)
                .vendorsConfirmed(allVendorsAccepted)
                .eventConfirmed(isConfirmed)
                .venueName(venueName)
                .build();
    }
}
