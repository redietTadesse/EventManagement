package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.AppNotification.Destination;
import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.entities.PostEventReport;
import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.VendorAssignment;
import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.entities.VendorBookedDate;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.IncidentReportStatus;
import com.aicc.eventmanagement.enums.IncidentType;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.enums.SelectionReason;
import com.aicc.eventmanagement.enums.VendorAssignmentStatus;
import com.aicc.eventmanagement.events.VendorAssignmentEvent;
import com.aicc.eventmanagement.events.WorkflowTransitionEvent;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.payload.CreateVendorRequest;
import com.aicc.eventmanagement.payload.PostEventReportResponse;
import com.aicc.eventmanagement.payload.UpdateVendorRequest;
import com.aicc.eventmanagement.payload.VendorDecisionPreviewResponse;
import com.aicc.eventmanagement.payload.VendorPerformanceResponse;
import com.aicc.eventmanagement.payload.VendorReviewResponse;
import com.aicc.eventmanagement.payload.VendorTrailResponse;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.PostEventReportRepository;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.repositories.VendorBookedDateRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import com.aicc.eventmanagement.util.CategoryUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.lang.Nullable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Manages vendor accounts and event assignments from selection through completion. */
@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class VendorService {

    private static final int MAX_RANKED_BACKUPS = 3;

    private final VendorRepository vendorRepository;
    private final VendorBookedDateRepository bookedDateRepository;
    private final VendorAssignmentRepository assignmentRepository;
    private final EventRepository eventRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final WorkflowEngine workflowEngine;
    private final VendorRankingService rankingService;
    private final VendorEligibilityService eligibilityService;
    private final VendorRatingService ratingService;
    private final NotificationService notifications;
    private final AutomaticAssistance assistance;
    private final PasswordEncoder passwordEncoder;
    private final PostEventReportRepository reportRepository;
    private final PasswordRecoveryService passwordRecovery;

    private static final List<String> NO_SHOW_KEYWORDS = List.of(
            "no show", "no-show", "no_show",
            "never arrived", "didn't arrive", "did not arrive",
            "never came", "didn't come", "did not come",
            "didn't show", "did not show", "didn't show up", "did not show up",
            "no one came", "absent"
    );

    /** Creates the vendor profile and its active login account together. */
    @Transactional
    public Vendor createVendor(CreateVendorRequest req) {
        if (userRepository.existsByUsername(req.getUsername()))
            throw new BusinessException("Username taken", "USERNAME_TAKEN");
        if (userRepository.existsByEmail(req.getEmail()))
            throw new BusinessException("Email taken", "EMAIL_TAKEN");

        User user = User.builder()
                .username(req.getUsername())
                .email(req.getEmail())
                .passwordHash(passwordEncoder.encode(req.getPassword()))
                .fullName(req.getFullName() != null ? req.getFullName() : req.getCompanyName())
                .phone(req.getPhone())
                .role(Role.VENDOR)
                .isActive(true)
                .build();
        userRepository.save(user);

        Vendor vendor = Vendor.builder()
                .userId(user.getId())
                .companyName(req.getCompanyName())
                .serviceCategory(requireKnownCategory(req.getServiceCategory()))
                .description(req.getDescription())
                .phone(req.getPhone())
                .email(req.getEmail())
                .rating(0.0)
                .tin(normalizeTin(req.getTin()))
                .insuranceExpiryDate(req.getInsuranceExpiryDate())
                .isActive(true)
                .build();
        Vendor saved = vendorRepository.save(vendor);
        passwordRecovery.sendVendorSetupLink(user, "Your AICC vendor account is ready");
        return saved;
    }

    private String normalizeTin(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String requireKnownCategory(String category) {
        String canonical = CategoryUtils.canonicalize(category);
        if (!CategoryUtils.isKnownCategory(canonical)) {
            throw new BusinessException("Unsupported vendor service category", "VENDOR_CATEGORY_MISMATCH");
        }
        return canonical;
    }

    @Transactional
    public Vendor updateVendor(Long id, UpdateVendorRequest req) {
        Vendor vendor = getVendorById(id);

        if (req.getCompanyName() != null)      vendor.setCompanyName(req.getCompanyName());
        if (req.getServiceCategory() != null)  vendor.setServiceCategory(requireKnownCategory(req.getServiceCategory()));
        if (req.getDescription() != null)      vendor.setDescription(req.getDescription());
        if (req.isTinProvided())              vendor.setTin(normalizeTin(req.getTin()));
        if (req.getPhone() != null)            vendor.setPhone(req.getPhone());
        if (req.getEmail() != null)            vendor.setEmail(req.getEmail());
        if (req.getActive() != null)           vendor.setActive(req.getActive());
        if (req.isInsuranceExpiryDateProvided()) vendor.setInsuranceExpiryDate(req.getInsuranceExpiryDate());

        log.info("Updated vendor {}", id);
        return vendorRepository.save(vendor);
    }

    /** Toggles vendor activation while preserving terminated vendors' active login accounts. */
    @Transactional
    public Vendor toggleActive(Long id) {
        Vendor vendor = getVendorById(id);
        boolean willBeActive = !vendor.isActive();

        if (willBeActive && vendor.isFlaggedForDeactivation()) {
            long strikes = reportRepository.countByVendorIdAndIncidentTypeAndStatus(
                    id, IncidentType.NO_SHOW, IncidentReportStatus.CONFIRMED);
            if (strikes >= 3) {
                throw new BusinessException(
                        "Cannot reactivate: vendor has " + strikes
                                + " confirmed strike(s). Revoke at least "
                                + (strikes - 2) + " strike(s) first.",
                        "STRIKES_REMAIN");
            }
            vendor.setFlaggedForDeactivation(false);
        }

        if (!vendor.isFlaggedForDeactivation() && vendor.getUserId() != null) {
            userRepository.findById(vendor.getUserId()).ifPresent(u -> {
                boolean activating = willBeActive && !u.isActive();
                if (u.isActive() != willBeActive) {
                    u.setActive(willBeActive);
                    userRepository.save(u);
                }
                if (activating) {
                    notifications.requestEmail(u.getEmail(), "Your vendor account is active",
                            "Sign in to the vendor portal with the username " + u.getUsername() + ".", "/login/vendor");
                }
            });
        }

        vendor.setActive(willBeActive);
        // A terminated vendor's account remains active for the appeal notice.

        log.info("Toggled vendor {} active -> {}", id, willBeActive);
        return vendorRepository.save(vendor);
    }

    @Transactional(readOnly = true)
    public List<Vendor> getTerminatedVendors() {
        return vendorRepository.findByFlaggedForDeactivation(true);
    }

    @Transactional
    public Vendor reactivateVendor(Long id) {
        Vendor vendor = getVendorById(id);

        long confirmedStrikes = reportRepository.countByVendorIdAndIncidentTypeAndStatus(
                id, IncidentType.NO_SHOW, IncidentReportStatus.CONFIRMED);

        if (confirmedStrikes >= 3) {
            throw new BusinessException(
                    "Cannot reactivate: vendor still has " + confirmedStrikes
                            + " confirmed no-show strike(s). Revoke at least "
                            + (confirmedStrikes - 2) + " strike(s) first.",
                    "STRIKES_REMAIN");
        }

        vendor.setActive(true);
        vendor.setFlaggedForDeactivation(false);
        // Note: we do NOT reactivate the user account here, because we never
        // deactivated it during termination. The vendor's user account stays
        // active throughout so they can log in and see the termination notice.
        log.info("Reactivated vendor {} (id={}, {} confirmed strikes remain)",
                vendor.getCompanyName(), id, confirmedStrikes);
        return vendorRepository.save(vendor);
    }

    @Transactional(readOnly = true)
    public List<PostEventReportResponse> getConfirmedStrikesForVendor(Long vendorId) {
        return reportRepository.findByVendorIdAndIncidentTypeAndStatus(
                        vendorId, IncidentType.NO_SHOW, IncidentReportStatus.CONFIRMED)
                .stream()
                .map(PostEventReportResponse::from)
                .toList();
    }

    @Transactional
    public void revokeStrike(Long vendorId, Long reportId) {
        Vendor vendor = getVendorById(vendorId);

        PostEventReport report = reportRepository.findById(reportId)
                .orElseThrow(() -> new EntityNotFoundException("PostEventReport", reportId));

        if (report.getVendor() == null || !report.getVendor().getId().equals(vendorId)) {
            throw new BusinessException("Report does not belong to this vendor", "INVALID_REPORT");
        }
        if (report.getIncidentType() != IncidentType.NO_SHOW) {
            throw new BusinessException("Only no-show strikes can be revoked", "INVALID_REPORT");
        }
        if (report.getStatus() != IncidentReportStatus.CONFIRMED) {
            throw new BusinessException("Only confirmed strikes can be revoked", "INVALID_REPORT");
        }

        report.setStatus(IncidentReportStatus.REJECTED);
        report.setReviewNotes((report.getReviewNotes() == null ? "" : report.getReviewNotes() + " | ")
                + "Revoked by admin");
        report.setReviewedAt(LocalDateTime.now());
        reportRepository.save(report);

        log.info("Revoked strike #{} for vendor {} (id={})",
                reportId, vendor.getCompanyName(), vendorId);
    }

    private static final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${app.vendor.offer-expiry-hours:72}")
    private long offerExpiryHours;

    private LocalDateTime offerDeadline() {
        return LocalDateTime.now().plusHours(offerExpiryHours);
    }

    private List<CategoryEscalation> buildEscalations(Event event) {
        List<String> requiredCategories = requiredCategoriesFor(event);

        if (requiredCategories.isEmpty()) {
            return List.of();
        }

        List<VendorAssignment> all = assignmentRepository.findByEventId(event.getId());

        return requiredCategories.stream()
                .map(category -> new CategoryEscalation(
                        event.getId(),
                        category,
                        all.stream()
                                .filter(a -> category.equals(a.getServiceCategory()))
                                .sorted(Comparator.comparing(VendorAssignment::getId))
                                .toList()))
                .toList();
    }

    public CategoryEscalation escalationFor(Event event, String category) {
        List<VendorAssignment> attempts = assignmentRepository
                .findByEventIdAndServiceCategory(event.getId(), category).stream()
                .sorted(Comparator.comparing(VendorAssignment::getId))
                .toList();
        return new CategoryEscalation(event.getId(), category, attempts);
    }

    private List<String> requiredCategoriesFor(Event event) {
        String stored = event.getRequiredCategories();
        List<String> selected = stored != null && !stored.isBlank()
                ? CategoryUtils.split(stored)
                : List.of();
        return CategoryUtils.externalVendorCategories(event.getInquiry().getEventType(), selected);
    }

    public List<Vendor> getAllVendors() {
        return vendorRepository.findAll();
    }

    public List<Vendor> getActiveVendors() {
        return vendorRepository.findByIsActive(true);
    }

    public Vendor getVendorById(Long id) {
        return vendorRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Vendor", id));
    }

    public List<Vendor> getVendorsByCategory(String category) {
        return vendorRepository.findByServiceCategory(category);
    }

    public List<Vendor> searchVendorsByName(String name) {
        return vendorRepository.findActiveByCompanyNameContaining(name);
    }

    public List<Vendor> findAvailableVendors(String category, LocalDate date) {
        return findAvailableVendors(category, date, null);
    }

    public List<Vendor> findAvailableVendors(String category, LocalDate date, Long excludeVendorId) {
        return vendorRepository.findByServiceCategoryIn(CategoryUtils.categoryVariants(category)).stream()
                .filter(Vendor::isActive)
                .filter(v -> !v.getId().equals(excludeVendorId))
                .filter(v -> eligibilityService.evaluate(v, category, date, null, null, Set.of()).eligible())
                .collect(Collectors.toList());
    }

    public boolean isVendorAvailable(Long vendorId, LocalDate date) {
        Vendor vendor = getVendorById(vendorId);
        return eligibilityService.evaluate(vendor, vendor.getServiceCategory(), date, null, null, Set.of()).eligible();
    }

    public boolean isVendorAvailableForEvent(Long vendorId, LocalDate date, Long eventId) {
        Vendor vendor = getVendorById(vendorId);
        Event event = eventRepository.findById(eventId).orElse(null);
        String eventType = event == null ? null : event.getInquiry().getEventType();
        return eligibilityService.evaluate(vendor, vendor.getServiceCategory(), date, eventId, eventType, Set.of()).eligible();
    }

    @Transactional(readOnly = true)
    public List<LocalDate> getBookedDates(Long vendorId) {
        getVendorById(vendorId);
        return bookedDateRepository.findByVendorId(vendorId).stream()
                .map(VendorBookedDate::getBookedDate).sorted().toList();
    }

    @Transactional
    public void addBookedDate(Long vendorId, LocalDate date) {
        Vendor vendor = getVendorById(vendorId);

        if (bookedDateRepository.existsByVendorIdAndBookedDate(vendorId, date)) {
            throw new BusinessException(
                    String.format("Vendor %s already has a booked date on %s", vendor.getCompanyName(), date),
                    "BOOKED_DATE_EXISTS"
            );
        }

        VendorBookedDate bookedDate = VendorBookedDate.builder()
                .vendor(vendor)
                .bookedDate(date)
                .build();

        bookedDateRepository.save(bookedDate);
        log.info("Added booked date {} for vendor {}", date, vendor.getCompanyName());
    }

    @Transactional
    public void removeBookedDate(Long vendorId, LocalDate date) {
        VendorBookedDate bookedDate = bookedDateRepository
                .findByVendorIdAndDate(vendorId, date);

        if (bookedDate == null) {
            throw new EntityNotFoundException("Booked date not found for vendor " + vendorId + " on " + date);
        }

        bookedDateRepository.delete(bookedDate);
        log.info("Removed booked date {} for vendor {}", date, vendorId);
    }

    /** Locks the event before assigning its currently required vendor categories. */
    public List<VendorAssignment> autoAssignForEvent(Long eventId) {
        Event event = lockEvent(eventId);

        return autoAssignForEvent(event);
    }

    /** Fills unattempted categories using valid preferences first, then ranked candidates. */
    public List<VendorAssignment> autoAssignForEvent(Event event) {
        ensureEventAcceptsAssignments(event);
        String eventType = event.getInquiry().getEventType();
        LocalDate eventDate = event.getInquiry().getEventDate();

        List<String> requiredCategories = requiredCategoriesFor(event);

        if (requiredCategories.isEmpty()) {
            log.info("Event {} needs no external services", event.getId());
            evaluateEventRollup(event, Role.COORDINATOR);
            return List.of();
        }

        log.info("Auto-assigning {} categories for event {} (type: {})",
                requiredCategories.size(), event.getId(), eventType);

        List<Long> preferredVendorIds = parsePreferredVendors(event.getInquiry());

        List<VendorAssignment> assignments = new ArrayList<>();

        for (String category : requiredCategories) {
            if (!escalationFor(event, category).attempts().isEmpty()) continue;
            VendorAssignment assignment = null;
            Set<Long> alreadyTried = Set.copyOf(
                    assignmentRepository.findTriedVendorIds(event.getId(), category));

            List<Long> requestedVendors = new ArrayList<>(preferredVendorIds);
            for (Long proposalVendor : proposalVendors(event.getInquiry(), category)) {
                if (!requestedVendors.contains(proposalVendor)) requestedVendors.add(proposalVendor);
            }
            if (!requestedVendors.isEmpty()) {
                List<Map<String, Object>> excludedPreferences = new ArrayList<>();
                for (Long vendorId : requestedVendors) {
                    Optional<Vendor> prefVendor = vendorId == null
                            ? Optional.empty()
                            : vendorRepository.findById(vendorId);
                    Vendor candidate = prefVendor.orElse(null);
                    VendorEligibilityService.EligibilityResult eligibility = eligibilityService.evaluate(
                            candidate, category, eventDate, event.getInquiry().getEndDate(), event.getId(), eventType, alreadyTried);
                    if (!eligibility.eligible()) {
                        excludedPreferences.add(excludedPreference(vendorId, candidate, eligibility.reason()));
                        continue;
                    }

                    if (candidate != null) {
                        assignment = workflowEngine.startAssignment(VendorAssignment.builder()
                                .event(event)
                                .vendor(candidate)
                                .vendorName(candidate.getCompanyName())
                                .serviceCategory(category)
                                .selectionReason(preferredVendorIds.contains(vendorId)
                                        ? SelectionReason.CLIENT_PREFERRED : SelectionReason.PROPOSAL_PREFERRED)
                                .decisionSnapshot(buildClientPreferredSnapshot(
                                        category, eventDate, candidate, excludedPreferences,
                                        preferredVendorIds.contains(vendorId)))
                                .assignedAt(LocalDateTime.now())
                                .expiresAt(offerDeadline())
                                .build());
                        log.info("Using CLIENT-PREFERRED vendor {} for category {} on event {}",
                                candidate.getCompanyName(), category, event.getId());
                        break;
                    }
                }
            }

            if (assignment == null) {
                Optional<VendorRankingService.Selection> selection =
                        rankingService.selectForEvent(event.getId(), eventType, category, eventDate, event.getInquiry().getEndDate());

                if (selection.isPresent()) {
                    VendorRankingService.Selection s = selection.get();
                    assignment = workflowEngine.startAssignment(VendorAssignment.builder()
                            .event(event)
                            .vendor(s.vendor())
                            .vendorName(s.vendor().getCompanyName())
                            .serviceCategory(category)
                            .rankingScore(s.score())
                            .selectionReason(s.reason())
                            .decisionSnapshot(s.reasoning())
                            .assignedAt(LocalDateTime.now())
                            .expiresAt(offerDeadline())
                            .build());
                    log.info("Auto-assigned {} to event {} for category {} (score {}, reason {})",
                            s.vendor().getCompanyName(), event.getId(), category,
                            s.score(), s.reason());
                }
            }

            if (assignment != null) {
                assignments.add(assignment);
                clearCoordinatorAction(event, category);
            } else {
                flagCoordinatorAction(event, category, "No eligible vendor was available for the initial offer.");
                log.warn("No vendor available for category {} on date {} for event {}",
                        category, eventDate, event.getId());
            }
        }

        List<VendorAssignment> saved = new ArrayList<>();
        if (!assignments.isEmpty()) {
            saved = assignmentRepository.saveAll(assignments);
            saved.forEach(a -> eventPublisher.publishEvent(new VendorAssignmentEvent(this, a)));
        }

        eventRepository.save(event);
        evaluateEventRollup(event, Role.COORDINATOR);

        return saved;
    }

    private void requireEligible(Vendor vendor, Event event, String category, Set<Long> excludedVendorIds) {
        ensureEventAcceptsAssignments(event);
        VendorEligibilityService.EligibilityResult result = eligibilityService.evaluate(
                vendor, category, event.getInquiry().getEventDate(), event.getInquiry().getEndDate(), event.getId(),
                event.getInquiry().getEventType(), excludedVendorIds);
        if (!result.eligible()) {
            throw new BusinessException(result.reason(), result.code());
        }
    }

    private void ensureEventAcceptsAssignments(Event event) {
        EventStatus status = event.getStatus();
        if (status == EventStatus.CONFIRMED || status == EventStatus.COMPLETED
                || status == EventStatus.CANCELLED || status == EventStatus.CLOSED) {
            throw new BusinessException("Cannot change vendor assignments for a confirmed or closed event", "EVENT_NOT_OPEN");
        }
    }

    private String requireCoordinatorReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessException("A reason is required for coordinator assignments", "COORDINATOR_REASON_REQUIRED");
        }
        String normalized = reason.trim();
        if (normalized.length() > 500) {
            throw new BusinessException("Coordinator assignment reason cannot exceed 500 characters", "INVALID_REASON");
        }
        return normalized;
    }

    private String buildCoordinatorDecisionSnapshot(String category, LocalDate eventDate, Vendor vendor,
                                                    String reason, Long actorId, String actorUsername,
                                                    SelectionReason selectionReason) {
        Map<String, Object> selected = new LinkedHashMap<>();
        selected.put("vendorId", vendor.getId());
        selected.put("vendorName", vendor.getCompanyName());
        selected.put("score", null);
        selected.put("rank", null);
        selected.put("status", "Selected");
        selected.put("reason", reason);

        Map<String, Object> actor = new LinkedHashMap<>();
        actor.put("userId", actorId);
        actor.put("username", actorUsername);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("category", category);
        snapshot.put("eventDate", eventDate == null ? null : eventDate.toString());
        snapshot.put("selectedVendorId", vendor.getId());
        snapshot.put("selectedVendorName", vendor.getCompanyName());
        snapshot.put("selectionReason", selectionReason.name());
        snapshot.put("reasoning", reason);
        snapshot.put("actor", actor);
        snapshot.put("considered", List.of(selected));
        snapshot.put("excluded", List.of());

        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize coordinator assignment snapshot", e);
        }
    }

    private Map<String, Object> excludedPreference(Long vendorId, Vendor vendor, String reason) {
        Map<String, Object> excluded = new LinkedHashMap<>();
        excluded.put("vendorId", vendorId);
        excluded.put("vendorName", vendor != null ? vendor.getCompanyName() : null);
        excluded.put("score", null);
        excluded.put("status", "Unavailable");
        excluded.put("reason", reason);
        return excluded;
    }

    private String buildClientPreferredSnapshot(String category, LocalDate eventDate, Vendor selected,
                                                List<Map<String, Object>> excluded, boolean clientPreferred) {
        String source = clientPreferred ? "Selected from the client's preferred vendor list"
                : "Selected from the vendors listed in the accepted proposal";
        Map<String, Object> selectedCandidate = new LinkedHashMap<>();
        selectedCandidate.put("vendorId", selected.getId());
        selectedCandidate.put("vendorName", selected.getCompanyName());
        selectedCandidate.put("score", null);
        selectedCandidate.put("rank", null);
        selectedCandidate.put("status", "Selected");
        selectedCandidate.put("reason", source);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("category", category);
        snapshot.put("eventDate", eventDate.toString());
        snapshot.put("selectedVendorId", selected.getId());
        snapshot.put("selectedVendorName", selected.getCompanyName());
        snapshot.put("selectionReason", (clientPreferred ? SelectionReason.CLIENT_PREFERRED
                : SelectionReason.PROPOSAL_PREFERRED).name());
        snapshot.put("reasoning", source);
        snapshot.put("considered", List.of(selectedCandidate));
        snapshot.put("excluded", excluded);

        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize preferred vendor decision snapshot", e);
        }
    }

    private List<Long> proposalVendors(Inquiry inquiry, String category) {
        if (inquiry.getProposal() == null || inquiry.getProposal().isBlank()) return List.of();
        try {
            var shortlist = objectMapper.readTree(inquiry.getProposal()).path("vendorShortlist");
            var selected = shortlist.isArray()
                    ? java.util.stream.StreamSupport.stream(shortlist.spliterator(), false)
                        .filter(group -> category.equals(group.path("category").asText()))
                        .map(group -> group.path("vendors")).findFirst().orElse(null)
                    : shortlist.path(category);
            if (selected == null || !selected.isArray()) return List.of();
            List<Long> ids = new ArrayList<>();
            for (var value : selected) {
                var id = value.isObject() ? value.path("id") : value;
                if (id.canConvertToLong() && id.asLong() > 0) ids.add(id.asLong());
            }
            return ids;
        } catch (JsonProcessingException ex) {
            log.warn("Could not read proposal vendor choices for inquiry {}", inquiry.getId());
            return List.of();
        }
    }

    private List<Long> parsePreferredVendors(Inquiry inquiry) {
        if (inquiry.getPreferredVendorIds() == null || inquiry.getPreferredVendorIds().isBlank()) {
            return List.of();
        }
        try {
            List<Long> parsed = objectMapper.readValue(
                    inquiry.getPreferredVendorIds(), new TypeReference<List<Long>>() {});
            return parsed == null ? List.of() : parsed;
        } catch (Exception e) {
            log.warn("Failed to parse preferred vendors for inquiry {}: {}", inquiry.getId(), e.getMessage());
            return List.of();
        }
    }

    /** Creates a coordinator-selected offer after eligibility and assignment-state checks. */
    @Transactional
    public VendorAssignment manualAssign(Long eventId, String category, Long vendorId) {
        return manualAssign(eventId, category, vendorId, "Coordinator manual assignment", null, null, null);
    }

    public VendorAssignment manualAssign(Long eventId, String category, Long vendorId,
                                         String reason, String serviceOrder, Long coordinatorId, String coordinatorUsername) {
        Event event = lockEvent(eventId);

        Vendor vendor = getVendorById(vendorId);
        LocalDate eventDate = event.getInquiry().getEventDate();
        requireEligible(vendor, event, category,
                Set.copyOf(assignmentRepository.findTriedVendorIds(eventId, category)));
        String normalizedReason = requireCoordinatorReason(reason);

        CategoryEscalation escalation = escalationFor(event, category);

        if (escalation.isResolved()) {
            throw new BusinessException(
                    String.format("Category '%s' is already filled for this event", category),
                    "CATEGORY_ALREADY_ASSIGNED"
            );
        }

        if (escalation.isPending()) {
            throw new BusinessException(
                    String.format("Category '%s' already has an offer awaiting a response", category),
                    "CATEGORY_OFFER_OUTSTANDING"
            );
        }

        escalation.currentAttempt()
                .filter(a -> a.getStatus() == VendorAssignmentStatus.OPEN)
                .ifPresent(open -> {
                    workflowEngine.transition(open, VendorAssignmentStatus.CANCELLED, Role.COORDINATOR);
                    assignmentRepository.save(open);
                    log.info("Cancelled open pool row {} superseded by manual assignment", open.getId());
                });

        VendorAssignment assignment = workflowEngine.startAssignment(VendorAssignment.builder()
                .event(event)
                .vendor(vendor)
                .vendorName(vendor.getCompanyName())
                .serviceCategory(category)
                .selectionReason(SelectionReason.COORDINATOR_MANUAL)
                .decisionSnapshot(buildCoordinatorDecisionSnapshot(
                        category, eventDate, vendor, normalizedReason, coordinatorId, coordinatorUsername,
                        SelectionReason.COORDINATOR_MANUAL))
                .serviceOrder(serviceOrder)
                .assignedAt(LocalDateTime.now())
                .expiresAt(offerDeadline())
                .build());

        VendorAssignment saved = assignmentRepository.save(assignment);

        eventPublisher.publishEvent(new VendorAssignmentEvent(this, saved));

        clearCoordinatorAction(event, category);
        eventRepository.save(event);
        evaluateEventRollup(event, Role.COORDINATOR);
        log.info("Manual assignment: {} for event {} category {}",
                vendor.getCompanyName(), eventId, category);

        return saved;
    }

    // ============ VENDOR RESPONSE ============

    /** Records the vendor's response and advances sourcing when an offer is declined. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VendorAssignment respondToAssignment(Long assignmentId, String response, String declineReason) {
        Long eventId = assignmentRepository.findEventIdForAssignment(assignmentId)
                .orElseThrow(() -> new EntityNotFoundException("Assignment", assignmentId));
        lockEvent(eventId);
        VendorAssignment assignment = assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new EntityNotFoundException("Assignment", assignmentId));

        if (assignment.getStatus() != VendorAssignmentStatus.PENDING) {
            throw new BusinessException(
                    String.format("Assignment is not pending (current status: %s)", assignment.getStatus()),
                    "ASSIGNMENT_NOT_PENDING"
            );
        }

        if (assignment.getExpiresAt() != null && !assignment.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new BusinessException("This offer has passed its response deadline", "OFFER_EXPIRED");
        }

        LocalDate eventDate = assignment.getEvent().getInquiry().getEventDate();
        boolean accepted = "ACCEPTED".equalsIgnoreCase(response);
        boolean declined = "DECLINED".equalsIgnoreCase(response);

        if (!accepted && !declined) {
            throw new BusinessException(
                    "Invalid response. Must be 'ACCEPTED' or 'DECLINED'",
                    "INVALID_RESPONSE"
            );
        }

        if (accepted) {
            Event event = assignment.getEvent();
            String category = assignment.getServiceCategory();
            LocalDate endDate = event.getInquiry().getEndDate();
            String eventType = event.getInquiry().getEventType();
            Set<Long> excluded = Set.copyOf(assignmentRepository.findDeclinedVendorIds(event.getId(), category));
            VendorEligibilityService.EligibilityResult eligibility = eligibilityService.evaluate(
                    assignment.getVendor(), category, eventDate, endDate, event.getId(), eventType,
                    excluded, assignment.isReconfirmation());
            if (!eligibility.eligible()) {
                throw new BusinessException(
                        eligibility.reason(), eligibility.code()
                );
            }
            workflowEngine.transition(assignment, VendorAssignmentStatus.ACCEPTED, Role.VENDOR);
            assignment.setReconfirmation(false);
            assignment.setRespondedAt(LocalDateTime.now());
            VendorAssignment saved = assignmentRepository.save(assignment);
            eventPublisher.publishEvent(new VendorAssignmentEvent(this, saved));
            evaluateEventRollup(assignment.getEvent(), Role.VENDOR);
            return saved;
        }

        workflowEngine.transition(assignment, VendorAssignmentStatus.DECLINED, Role.VENDOR);
        assignment.setReconfirmation(false);
        assignment.setDeclineReason(declineReason);
        assignment.setRespondedAt(LocalDateTime.now());
        assignmentRepository.save(assignment);

        eventPublisher.publishEvent(new VendorAssignmentEvent(this, assignment));

        advanceAfterFailedAttempt(assignment, Role.VENDOR);
        evaluateEventRollup(assignment.getEvent(), Role.VENDOR);

        return assignment;
    }

    // ============ ADVANCE AFTER A FAILED ATTEMPT ============

    /** Try the next ranked candidate within the automatic offer limit. */
    /** Keeps a declined or expired offer in history and makes a new offer or open slot. */
    @Transactional
    public void advanceAfterFailedAttempt(VendorAssignment failedAttempt, Role triggeringRole) {
        Event event = failedAttempt.getEvent();
        String category = failedAttempt.getServiceCategory();
        LocalDate eventDate = event.getInquiry().getEventDate();

        log.info("Advancing category {} for event {} after attempt {} ended as {}",
                category, event.getId(), failedAttempt.getId(), failedAttempt.getStatus());

        if (hasEnded(event)) {
            flagCoordinatorAction(event, category, "The event dates have passed, so no other vendor was asked.");
            return;
        }

        SelectionReason reason = failedAttempt.getSelectionReason();
        if ((reason == SelectionReason.COORDINATOR_MANUAL && !isLegacyProposalChoice(failedAttempt))
                || reason == SelectionReason.COORDINATOR_FORCED
                || reason == SelectionReason.POOL_CLAIM) {
            flagCoordinatorAction(event, category, "The follow-up offer ended without acceptance.");
            return;
        }

        if (assignmentRepository.findTriedVendorIds(event.getId(), category).size() >= 1 + MAX_RANKED_BACKUPS) {
            flagCoordinatorAction(event, category, "All three automatic backup offers ended without acceptance.");
            return;
        }

        // Honour the remaining client and proposal preferences, in order, before falling back to ranking.
        Optional<VendorAssignment> preferredOffer = nextPreferredOffer(event, category, eventDate);
        if (preferredOffer.isPresent()) {
            VendorAssignment saved = assignmentRepository.save(preferredOffer.get());
            eventPublisher.publishEvent(new VendorAssignmentEvent(this, saved));
            log.info("Reassigned {} to next preferred vendor {} for event {}",
                    category, saved.getVendorName(), event.getId());
            return;
        }

        Optional<VendorRankingService.Selection> selection =
                rankingService.selectForEvent(event.getId(), event.getInquiry().getEventType(), category, eventDate, event.getInquiry().getEndDate());

        if (selection.isEmpty()) {
            flagCoordinatorAction(event, category, "No eligible untried vendor was available.");
            return;
        }

        VendorRankingService.Selection s = selection.get();

        VendorAssignment newAssignment = workflowEngine.startAssignment(VendorAssignment.builder()
                .event(event)
                .vendor(s.vendor())
                .vendorName(s.vendor().getCompanyName())
                .serviceCategory(category)
                .rankingScore(s.score())
                .selectionReason(s.reason())
                .decisionSnapshot(s.reasoning())
                .assignedAt(LocalDateTime.now())
                .expiresAt(offerDeadline())
                .build());

        VendorAssignment saved = assignmentRepository.save(newAssignment);

        eventPublisher.publishEvent(new VendorAssignmentEvent(this, saved));

        log.info("Reassigned {} to vendor {} for event {} (score {}, reason {})",
                category, s.vendor().getCompanyName(), event.getId(), s.score(), s.reason());
    }

    /**
     * Builds an offer for the next untried, eligible vendor from the client's preferences and then the
     * proposal shortlist, in their listed order. Empty when no preferred vendor is left to try.
     */
    private Optional<VendorAssignment> nextPreferredOffer(Event event, String category, LocalDate eventDate) {
        Inquiry inquiry = event.getInquiry();
        List<Long> preferredVendorIds = parsePreferredVendors(inquiry);
        List<Long> requested = new ArrayList<>(preferredVendorIds);
        for (Long proposalVendor : proposalVendors(inquiry, category)) {
            if (!requested.contains(proposalVendor)) requested.add(proposalVendor);
        }
        if (requested.isEmpty()) return Optional.empty();

        Set<Long> alreadyTried = Set.copyOf(assignmentRepository.findTriedVendorIds(event.getId(), category));
        List<Map<String, Object>> excludedPreferences = new ArrayList<>();
        for (Long vendorId : requested) {
            if (vendorId == null || alreadyTried.contains(vendorId)) continue;
            Vendor candidate = vendorRepository.findById(vendorId).orElse(null);
            VendorEligibilityService.EligibilityResult eligibility = eligibilityService.evaluate(
                    candidate, category, eventDate, inquiry.getEndDate(), event.getId(), inquiry.getEventType(), alreadyTried);
            if (candidate == null || !eligibility.eligible()) {
                excludedPreferences.add(excludedPreference(vendorId, candidate, eligibility.reason()));
                continue;
            }
            boolean clientPreferred = preferredVendorIds.contains(vendorId);
            return Optional.of(workflowEngine.startAssignment(VendorAssignment.builder()
                    .event(event)
                    .vendor(candidate)
                    .vendorName(candidate.getCompanyName())
                    .serviceCategory(category)
                    .selectionReason(clientPreferred ? SelectionReason.CLIENT_PREFERRED : SelectionReason.PROPOSAL_PREFERRED)
                    .decisionSnapshot(buildClientPreferredSnapshot(
                            category, eventDate, candidate, excludedPreferences, clientPreferred))
                    .assignedAt(LocalDateTime.now())
                    .expiresAt(offerDeadline())
                    .build()));
        }
        return Optional.empty();
    }

    private boolean isLegacyProposalChoice(VendorAssignment assignment) {
        // Earlier initial shortlist offers were labelled MANUAL. Preserve their
        // recorded history while distinguishing them from a human recovery offer.
        if (assignment.getDecisionSnapshot() == null) return false;
        try {
            return "Selected from the vendors listed in the accepted proposal".equals(
                    objectMapper.readTree(assignment.getDecisionSnapshot()).path("reasoning").asText());
        } catch (JsonProcessingException exception) {
            return false;
        }
    }

    @Transactional
    public void autoReassign(VendorAssignment declinedAssignment) {
        advanceAfterFailedAttempt(declinedAssignment, Role.VENDOR);
    }

    /** True from the day after the last event day, using the convention center's local date. */
    private boolean hasEnded(Event event) {
        LocalDate lastDay = event.getInquiry().getEndDate() != null
                ? event.getInquiry().getEndDate() : event.getInquiry().getEventDate();
        return lastDay != null && lastDay.isBefore(LocalDate.now(ZoneId.of("Africa/Addis_Ababa")));
    }

    private Event lockEvent(Long eventId) {
        return eventRepository.findByIdForUpdate(eventId)
                .orElseThrow(() -> new EntityNotFoundException("Event", eventId));
    }

    private void clearCoordinatorAction(Event event, String category) {
        List<String> unfilled = new ArrayList<>(CategoryUtils.split(event.getUnfilledCategories()));
        if (unfilled.remove(category)) {
            event.setUnfilledCategories(unfilled.isEmpty() ? null : String.join(",", unfilled));
        }
    }

    private void flagCoordinatorAction(Event event, String category, String reason) {
        List<String> unfilled = new ArrayList<>(CategoryUtils.split(event.getUnfilledCategories()));
        if (unfilled.contains(category)) return;
        unfilled.add(category);
        assistance.record(event.getInquiry(), event.getId(), "VENDORS", "A service needs coordinator review",
                category + " · " + reason, true);
        event.setUnfilledCategories(String.join(",", unfilled));
        eventRepository.save(event);
        User coordinator = event.getInquiry().getCoordinator();
        if (coordinator != null) {
            notifications.notifyUser(coordinator.getId(), Destination.COORDINATOR_EVENT, event.getId(),
                    "Vendor service needs coordinator action", category + " for " + event.getName() + ". " + reason);
        }
    }

    // ============ OFFER EXPIRY ============

    /**
     * Expire offers whose deadline has passed and advance each category.
     *
     * Attributed to VENDOR because the cause is the vendor failing to act, the same
     * actor as a decline. That also keeps the resulting event rollup inside the roles
     * already permitted for AWAITING_VENDORS to NEEDS_COORDINATOR.
     */
    /** Expires overdue pending offers and advances each affected category. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int expireStaleOffers() {
        LocalDateTime now = LocalDateTime.now();
        List<VendorAssignmentRepository.DueOffer> stale = assignmentRepository.findExpiredPendingOffers(now);

        int expired = 0;

        for (VendorAssignmentRepository.DueOffer offer : stale) {
            lockEvent(offer.getEventId());
            VendorAssignment assignment = assignmentRepository.findById(offer.getId()).orElse(null);
            if (assignment == null || assignment.getStatus() != VendorAssignmentStatus.PENDING
                    || assignment.getExpiresAt() == null || assignment.getExpiresAt().isAfter(now)) continue;
            workflowEngine.transition(assignment, VendorAssignmentStatus.EXPIRED, Role.VENDOR);
            assignmentRepository.save(assignment);

            eventPublisher.publishEvent(new VendorAssignmentEvent(this, assignment));

            advanceAfterFailedAttempt(assignment, Role.VENDOR);
            evaluateEventRollup(assignment.getEvent(), Role.VENDOR);

            expired++;
            log.info("Expired assignment {} (vendor {}, category {}, deadline {})",
                    assignment.getId(),
                    assignment.getVendorName(),
                    assignment.getServiceCategory(),
                    assignment.getExpiresAt());
        }

        return expired;
    }

    /** Completes accepted vendor assignments as part of event completion. */
    @Transactional
    public void completeAssignmentsForEvent(Long eventId, Role triggeringRole) {
        List<VendorAssignment> assignments = assignmentRepository.findByEventId(eventId);
        int closed = 0;
        for (VendorAssignment a : assignments) {
            if (a.getStatus() == VendorAssignmentStatus.ACCEPTED) {
                workflowEngine.transition(a, VendorAssignmentStatus.COMPLETED, triggeringRole);
                assignmentRepository.save(a);
                eventPublisher.publishEvent(new VendorAssignmentEvent(this, a));
                closed++;
            }
        }
        log.info("Completed {} accepted assignment(s) for event {}", closed, eventId);
    }

    /** Cancels live vendor assignments when their event is cancelled. */
    @Transactional
    public void cancelAssignmentsForEvent(Long eventId, Role triggeringRole) {
        List<VendorAssignment> assignments = assignmentRepository.findByEventId(eventId);
        int cancelled = 0;
        for (VendorAssignment a : assignments) {
            VendorAssignmentStatus s = a.getStatus();
            if (s == VendorAssignmentStatus.ACCEPTED
                    || s == VendorAssignmentStatus.PENDING
                    || s == VendorAssignmentStatus.OPEN) {
                workflowEngine.transition(a, VendorAssignmentStatus.CANCELLED, triggeringRole);
                assignmentRepository.save(a);
                eventPublisher.publishEvent(new VendorAssignmentEvent(this, a));
                cancelled++;
            }
        }
        log.info("Cancelled {} assignment(s) for event {}", cancelled, eventId);
    }

    private void evaluateEventRollup(Event event, Role triggeringRole) {
        EventStatus current = event.getStatus();
        if (current == EventStatus.CONFIRMED
                || current == EventStatus.COMPLETED
                || current == EventStatus.CANCELLED
                || current == EventStatus.CLOSED) {
            return;
        }

        List<CategoryEscalation> escalations = buildEscalations(event);

        if (escalations.isEmpty() && !isVenueOnly(event)) {
            log.warn("Event {} has no recorded service selection - skipping rollup evaluation", event.getId());
            return;
        }

        boolean anyExhausted = escalations.stream().anyMatch(CategoryEscalation::isExhausted);
        boolean allResolved = escalations.stream().allMatch(CategoryEscalation::isResolved);

        EventStatus target;
        if (anyExhausted) {
            target = EventStatus.NEEDS_COORDINATOR;
        } else if (allResolved) {
            target = EventStatus.CONFIRMED;
        } else {
            target = EventStatus.AWAITING_VENDORS;
        }

        if (current == target) {
            return;
        }

        workflowEngine.transition(event, target, triggeringRole);
        eventRepository.save(event);

        eventPublisher.publishEvent(new WorkflowTransitionEvent(
                this,
                current,
                target,
                "EVENT-" + event.getId(),
                triggeringRole
        ));

        log.info("Event {} rollup: {} -> {} (anyExhausted={}, allResolved={}, triggeringRole={})",
                event.getId(), current, target, anyExhausted, allResolved, triggeringRole);
    }

    /** Atomically claims an open pool assignment so only one vendor can win the offer. */
    @Transactional
    public VendorAssignment claimOpenAssignment(Long assignmentId, Long vendorId) {
        VendorAssignment assignment = assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new EntityNotFoundException("Assignment", assignmentId));

        if (assignment.getStatus() != VendorAssignmentStatus.OPEN) {
            throw new BusinessException(
                    String.format("Assignment is not open (current status: %s)", assignment.getStatus()),
                    "ASSIGNMENT_NOT_OPEN");
        }

        EventStatus eventStatus = assignment.getEvent().getStatus();
        if (eventStatus == EventStatus.COMPLETED
                || eventStatus == EventStatus.CANCELLED
                || eventStatus == EventStatus.CLOSED) {
            throw new BusinessException(
                    "Cannot claim an assignment for a closed event",
                    "EVENT_NOT_OPEN");
        }

        Vendor vendor = getVendorById(vendorId);
        LocalDate eventDate = assignment.getEvent().getInquiry().getEventDate();
        requireEligible(vendor, assignment.getEvent(), assignment.getServiceCategory(),
                Set.copyOf(assignmentRepository.findTriedVendorIds(
                        assignment.getEvent().getId(), assignment.getServiceCategory())));

        int rowsUpdated = workflowEngine.claimOpenAssignment(assignmentRepository,
                assignmentId, vendorId, offerDeadline(), Role.VENDOR);
        if (rowsUpdated == 0) {
            throw new BusinessException(
                    "Assignment was claimed by another vendor",
                    "ASSIGNMENT_ALREADY_CLAIMED");
        }

        assignment = assignmentRepository.findById(assignmentId).orElseThrow();
        eventPublisher.publishEvent(new VendorAssignmentEvent(this, assignment));
        log.info("Vendor {} claimed open assignment {}", vendorId, assignmentId);
        evaluateEventRollup(assignment.getEvent(), Role.VENDOR);
        return assignment;
    }

    public List<VendorAssignment> getAssignmentsByEvent(Long eventId) {
        return assignmentRepository.findDetailedByEventId(eventId);
    }

    public List<VendorAssignment> getAssignmentsByVendor(Long vendorId) {
        return assignmentRepository.findDetailedByVendorId(vendorId);
    }

    @Transactional(readOnly = true)
    public VendorPerformanceResponse getVendorPerformance(Long vendorId) {
        Vendor vendor = getVendorById(vendorId);
        List<VendorAssignment> assignments = assignmentRepository.findByVendorId(vendorId);

        long completed = assignments.stream()
                .filter(a -> a.getStatus() == VendorAssignmentStatus.COMPLETED)
                .count();
        long declined = assignments.stream()
                .filter(a -> a.getStatus() == VendorAssignmentStatus.DECLINED)
                .count();
        long accepted = assignments.stream()
                .filter(a -> a.getStatus() == VendorAssignmentStatus.ACCEPTED)
                .count();

        List<VendorReviewResponse> reviews = assignments.stream()
                .filter(a -> a.getStatus() == VendorAssignmentStatus.COMPLETED && a.getVendorRating() != null)
                .sorted(Comparator.comparing(
                        VendorAssignment::getUpdatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(VendorReviewResponse::from)
                .toList();
        double averageRating = ratingService.calculateVendorRating(vendor);

        return VendorPerformanceResponse.builder()
                .vendorId(vendor.getId())
                .companyName(vendor.getCompanyName())
                .averageRating(averageRating)
                .totalReviews(reviews.size())
                .completedAssignments(completed)
                .declinedAssignments(declined)
                .acceptedAssignments(accepted)
                .recentReviews(reviews.stream().limit(5).toList())
                .build();
    }

    @Transactional(readOnly = true)
    public List<VendorReviewResponse> getVendorReviews(Long vendorId) {
        getVendorById(vendorId);
        return assignmentRepository.findByVendorId(vendorId).stream()
                .filter(a -> a.getStatus() == VendorAssignmentStatus.COMPLETED && a.getVendorRating() != null)
                .sorted(Comparator.comparing(
                        VendorAssignment::getUpdatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(VendorReviewResponse::from)
                .toList();
    }

    public VendorAssignment getAssignmentById(Long id) {
        return assignmentRepository.findDetailedById(id)
                .orElseThrow(() -> new EntityNotFoundException("Assignment", id));
    }

    @Transactional
    public VendorAssignment rateAssignment(Long assignmentId, Integer rating, String comment, Long clientId) {
        VendorAssignment assignment = getAssignmentById(assignmentId);

        if (!assignment.getEvent().getInquiry().getClientId().equals(clientId)) {
            throw new BusinessException("Not your event", "ACCESS_DENIED");
        }
        if (assignment.getStatus() != VendorAssignmentStatus.COMPLETED) {
            throw new BusinessException(
                    "Can only rate completed assignments", "INVALID_STATE");
        }
        if (assignment.getEvent().getStatus() != EventStatus.COMPLETED) {
            throw new BusinessException(
                    "Can only rate after the event is completed", "INVALID_STATE");
        }
        if (assignment.getVendor() == null) {
            throw new BusinessException("No vendor assigned to rate", "INVALID_STATE");
        }

        assignment.setVendorRating(rating.doubleValue());
        assignment.setVendorRatingComment(comment);
        VendorAssignment saved = assignmentRepository.save(assignment);

        Vendor vendor = assignment.getVendor();
        double average = ratingService.calculateVendorRating(vendor);
        vendor.setRating(average);
        vendorRepository.save(vendor);

        flagNoShowFromCommentIfApplicable(saved, rating, comment);

        return saved;
    }

    private void flagNoShowFromCommentIfApplicable(VendorAssignment assignment,
                                                   Integer rating, String comment) {
        if (rating == null || rating > 2) return;
        if (comment == null || comment.isBlank()) return;

        String lower = comment.toLowerCase(Locale.ROOT);
        String matched = NO_SHOW_KEYWORDS.stream()
                .filter(lower::contains)
                .findFirst()
                .orElse(null);
        if (matched == null) return;

        if (reportRepository.existsByEventIdAndVendorIdAndIncidentType(
                assignment.getEvent().getId(),
                assignment.getVendor().getId(),
                IncidentType.NO_SHOW)) {
            log.info("Skipping COMMENT_FLAG for assignment {} — a no-show report already exists",
                    assignment.getId());
            return;
        }

        PostEventReport report = PostEventReport.builder()
                .event(assignment.getEvent())
                .vendor(assignment.getVendor())
                .incidentType(IncidentType.NO_SHOW)
                .notes("Auto-flagged from rating comment. Matched keyword: \"" + matched
                        + "\". Comment: " + comment)
                .scorePenalty(20)
                .status(IncidentReportStatus.PENDING)
                .source("COMMENT_FLAG")
                .build();
        reportRepository.save(report);
        log.info("🚩 COMMENT_FLAG no-show created for vendor {} on event {}",
                assignment.getVendor().getCompanyName(), assignment.getEvent().getName());
    }

    public List<VendorAssignment> getPendingAssignmentsForVendor(Long vendorId) {
        return assignmentRepository.findByVendorIdAndStatus(vendorId, VendorAssignmentStatus.PENDING);
    }

    /** Reissues pending offers to affected vendors after moving the event dates. */
    @Transactional
    public int requestVendorReconfirmationForEventDateChange(Long eventId) {
        List<VendorAssignment> assignments = assignmentRepository.findByEventId(eventId);
        LocalDateTime newDeadline = offerDeadline();
        int reconfirmations = 0;
        for (VendorAssignment assignment : assignments) {
            if (assignment.getVendor() == null ||
                    (assignment.getStatus() != VendorAssignmentStatus.ACCEPTED &&
                            assignment.getStatus() != VendorAssignmentStatus.PENDING)) {
                continue;
            }

            VendorAssignmentStatus oldStatus = assignment.getStatus();
            if (oldStatus == VendorAssignmentStatus.ACCEPTED) {
                workflowEngine.transition(assignment, VendorAssignmentStatus.PENDING, Role.COORDINATOR);
                assignment.setReconfirmation(true);
            }
            assignment.setRespondedAt(null);
            assignment.setExpiresAt(newDeadline);
            VendorAssignment saved = assignmentRepository.save(assignment);
            eventPublisher.publishEvent(new VendorAssignmentEvent(this, saved));
            reconfirmations++;
        }
        return reconfirmations;
    }

    public List<String> getCategoriesForEventType(String eventType) {
        return CategoryUtils.externalVendorCategories(eventType, CategoryUtils.categoriesForEventType(eventType));
    }

    public List<String> getRequiredCategoriesFor(Event event) {
        return requiredCategoriesFor(event);
    }

    /** Returns the current ranker decision and exclusions without mutating assignment state. */
    @Transactional(readOnly = true)
    public VendorDecisionPreviewResponse previewVendorDecision(Long eventId, String category) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new EntityNotFoundException("Event", eventId));
        Inquiry inquiry = event.getInquiry();
        LocalDate eventDate = inquiry != null ? inquiry.getEventDate() : null;
        if (eventDate == null) {
            throw new BusinessException("Event date is required to evaluate vendors", "INVALID_EVENT_DATE");
        }

        VendorRankingService.DecisionPreview preview = rankingService.previewForEvent(
                eventId, inquiry.getEventType(), category, eventDate, inquiry.getEndDate());
        List<VendorDecisionPreviewResponse.EligibleVendor> eligible = new ArrayList<>();
        for (int index = 0; index < preview.eligible().size(); index++) {
            VendorRankingService.Ranked candidate = preview.eligible().get(index);
            eligible.add(new VendorDecisionPreviewResponse.EligibleVendor(
                    candidate.vendor().getId(), candidate.vendor().getCompanyName(), index + 1,
                    candidate.score() * 100.0, candidate.rating(), candidate.qualityScore() * 100.0,
                    candidate.workloadScore() * 100.0, candidate.rotationScore() * 100.0,
                    "Passed the eligibility checks for this event."));
        }
        List<VendorDecisionPreviewResponse.ExcludedVendor> excluded = preview.excluded().stream()
                .map(candidate -> new VendorDecisionPreviewResponse.ExcludedVendor(
                        candidate.vendorId(), candidate.vendorName(), candidate.reason()))
                .toList();
        return new VendorDecisionPreviewResponse(eventId, category, eventDate, eligible, excluded);
    }

    /** True when the booking recorded an empty external service list and holds a venue. */
    private boolean isVenueOnly(Event event) {
        String stored = event.getRequiredCategories();
        return event.getVenueId() != null && stored != null && !stored.isBlank()
                && requiredCategoriesFor(event).isEmpty();
    }

    /** Names the required services that no vendor has accepted. */
    public List<String> unfilledCategories(Event event) {
        return buildEscalations(event).stream().filter(escalation -> !escalation.isResolved())
                .map(CategoryEscalation::category).toList();
    }

    public boolean hasAllCategoriesFilled(Event event) {
        return buildEscalations(event).stream().allMatch(CategoryEscalation::isResolved);
    }

    public long countActiveAssignmentsForVendor(Long vendorId) {
        return assignmentRepository.countActiveAndPendingByVendor(vendorId);
    }

    public Vendor getVendorByUser(String username) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new EntityNotFoundException("User", -1L));
        return vendorRepository.findByUserId(user.getId())
                .orElseThrow(() -> new EntityNotFoundException("Vendor", -1L));
    }

    @Nullable
    public Vendor getVendorByUserOptional(String username) {
        return userRepository.findByUsername(username)
                .flatMap(user -> vendorRepository.findByUserId(user.getId()))
                .orElse(null);
    }

    public List<VendorAssignment> getOpenAssignmentsForCategory(String category) {
        return assignmentRepository.findOpenAssignmentsForCategory(category,
                List.of(EventStatus.COMPLETED, EventStatus.CANCELLED, EventStatus.CLOSED));
    }

    public List<VendorAssignment> getEligibleOpenAssignmentsForVendor(Long vendorId) {
        Vendor vendor = getVendorById(vendorId);
        if (!vendor.isActive() || vendor.isFlaggedForDeactivation()) {
            return List.of();
        }
        return assignmentRepository.findOpenAssignmentsForCategories(
                        CategoryUtils.categoryVariants(vendor.getServiceCategory()),
                        List.of(EventStatus.COMPLETED, EventStatus.CANCELLED, EventStatus.CLOSED))
                .stream()
                .filter(assignment -> eligibilityService.evaluate(
                                vendor,
                                assignment.getServiceCategory(),
                                assignment.getEvent().getInquiry().getEventDate(),
                                assignment.getEvent().getInquiry().getEndDate(),
                                assignment.getEvent().getId(),
                                assignment.getEvent().getInquiry().getEventType(),
                                Set.copyOf(assignmentRepository.findTriedVendorIds(
                                        assignment.getEvent().getId(), assignment.getServiceCategory())))
                        .eligible())
                .toList();
    }

    public List<VendorAssignment> getOpenAssignmentsForCoordinator() {
        return assignmentRepository.findByStatus(VendorAssignmentStatus.OPEN);
    }

    /** Lets a coordinator force an eligible vendor into an existing open pool slot. */
    @Transactional
    public VendorAssignment forceAssignToOpenAssignment(Long assignmentId, Long vendorId) {
        return forceAssignToOpenAssignment(
                assignmentId, vendorId, null, "Coordinator force assignment", null, null, null);
    }

    public VendorAssignment forceAssignToOpenAssignment(Long assignmentId, Long vendorId, String category,
                                                        String reason, String serviceOrder, Long actorId, String actorUsername) {
        VendorAssignment assignment = assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new EntityNotFoundException("Assignment", assignmentId));

        if (assignment.getStatus() != VendorAssignmentStatus.OPEN) {
            throw new BusinessException(
                    String.format("Assignment is not open (current status: %s)", assignment.getStatus()),
                    "ASSIGNMENT_NOT_OPEN");
        }

        Vendor vendor = vendorRepository.findById(vendorId)
                .orElseThrow(() -> new EntityNotFoundException("Vendor", vendorId));
        String assignmentCategory = assignment.getServiceCategory();
        if (category != null && (assignmentCategory == null
                || !category.trim().equalsIgnoreCase(assignmentCategory.trim()))) {
            throw new BusinessException("Requested category does not match the open assignment", "VENDOR_CATEGORY_MISMATCH");
        }
        LocalDate eventDate = assignment.getEvent().getInquiry().getEventDate();
        requireEligible(vendor, assignment.getEvent(), assignmentCategory,
                Set.copyOf(assignmentRepository.findTriedVendorIds(
                        assignment.getEvent().getId(), assignmentCategory)));
        String normalizedReason = requireCoordinatorReason(reason);

        int rowsUpdated = workflowEngine.claimOpenAssignment(assignmentRepository,
                assignmentId, vendorId, offerDeadline(), Role.COORDINATOR);
        if (rowsUpdated == 0) {
            throw new BusinessException("Assignment is no longer open", "ASSIGNMENT_ALREADY_CLAIMED");
        }
        assignment = assignmentRepository.findById(assignmentId).orElseThrow();
        assignment.setVendor(vendor);
        assignment.setVendorName(vendor.getCompanyName());
        assignment.setSelectionReason(SelectionReason.COORDINATOR_FORCED);
        assignment.setDecisionSnapshot(buildCoordinatorDecisionSnapshot(
                assignmentCategory, eventDate, vendor, normalizedReason, actorId, actorUsername,
                SelectionReason.COORDINATOR_FORCED));
        assignment.setServiceOrder(serviceOrder);
        assignment.setAssignedAt(LocalDateTime.now());
        assignment.setExpiresAt(offerDeadline());
        assignment.setRespondedAt(null);
        VendorAssignment saved = assignmentRepository.save(assignment);

        eventPublisher.publishEvent(new VendorAssignmentEvent(this, saved));

        evaluateEventRollup(assignment.getEvent(), Role.COORDINATOR);

        log.info("Coordinator force-assigned vendor {} to open assignment {}", vendorId, assignmentId);
        return saved;
    }

    @Transactional(readOnly = true)
    public VendorTrailResponse getVendorTrail(Long eventId) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new EntityNotFoundException("Event", eventId));

        List<VendorAssignment> all = assignmentRepository.findByEventId(eventId);

        List<String> ordered = new ArrayList<>(requiredCategoriesFor(event));
        all.stream()
                .map(VendorAssignment::getServiceCategory)
                .distinct()
                .filter(c -> !ordered.contains(c))
                .forEach(ordered::add);

        List<VendorTrailResponse.CategoryTrail> categories = ordered.stream()
                .map(category -> toCategoryTrail(new CategoryEscalation(
                        eventId,
                        category,
                        all.stream()
                                .filter(a -> category.equals(a.getServiceCategory()))
                                .sorted(Comparator.comparing(VendorAssignment::getId))
                                .toList())))
                .toList();

        return new VendorTrailResponse(event.getId(), event.getName(), categories);
    }

    private VendorTrailResponse.CategoryTrail toCategoryTrail(CategoryEscalation escalation) {
        List<VendorAssignment> attempts = escalation.attempts();
        List<VendorTrailResponse.Attempt> rows = new ArrayList<>();

        for (int i = 0; i < attempts.size(); i++) {
            VendorAssignment next = (i + 1 < attempts.size()) ? attempts.get(i + 1) : null;
            rows.add(toAttempt(i + 1, attempts.get(i), next));
        }

        String state = escalation.isResolved()
                ? "RESOLVED"
                : escalation.isPending() ? "PENDING" : "EXHAUSTED";

        return new VendorTrailResponse.CategoryTrail(
                escalation.category(), state, rows.size(), rows);
    }

    private VendorTrailResponse.Attempt toAttempt(
            int number, VendorAssignment a, VendorAssignment next) {

        Vendor vendor = a.getVendor();

        LocalDateTime offeredAt = a.getAssignedAt() != null
                ? a.getAssignedAt()
                : a.getCreatedAt();

        return new VendorTrailResponse.Attempt(
                number,
                a.getId(),
                vendor == null ? null : vendor.getId(),
                a.getVendorName(),
                a.getStatus(),
                a.getRankingScore(),
                a.getSelectionReason(),
                a.getSelectionReason() == null ? null : a.getSelectionReason().getLabel(),
                offeredAt,
                a.getRespondedAt(),
                a.getExpiresAt(),
                a.getDeclineReason(),
                describeOutcome(a, next),
                a.getDecisionSnapshot()
        );
    }

    private String describeOutcome(VendorAssignment a, VendorAssignment next) {
        switch (a.getStatus()) {
            case ACCEPTED:
                return "accepted";
            case COMPLETED:
                return "completed";
            case CANCELLED:
                return "cancelled";
            case PENDING:
                return "awaiting response";
            case OPEN:
                return "open to the vendor pool";
            case DECLINED:
            case EXPIRED:
                if (next == null) {
                    return "needs coordinator action";
                }
                SelectionReason nextReason = next.getSelectionReason();
                if (nextReason == SelectionReason.POOL_OPENED
                        || nextReason == SelectionReason.POOL_CLAIM
                        || nextReason == SelectionReason.COORDINATOR_FORCED) {
                    return "opened to the vendor pool";
                }
                return next.getVendorName() == null
                        ? "advanced to the next attempt"
                        : "advanced to " + next.getVendorName();
            default:
                return null;
        }
    }
}
