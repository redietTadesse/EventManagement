package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.enums.VendorAssignmentStatus;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.repositories.VendorBookedDateRepository;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import com.aicc.eventmanagement.entities.VendorAssignment;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Detects vendor scheduling conflicts and ranks viable reassignment alternatives. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ConflictResolutionService {

    private final VendorRepository vendorRepository;
    private final VendorAssignmentRepository assignmentRepository;
    private final VendorBookedDateRepository bookedDateRepository;
    private final VendorRankingService rankingService;
    private final EventRepository eventRepository;

    // ============ CONFLICT DETECTION ============

    /**
     * Check if a vendor has conflicts on a given date
     * Returns list of conflicting assignments
     */
    /** Reports manual blocks and accepted assignments covering the given date. */
    public List<Conflict> getVendorConflicts(Long vendorId, LocalDate date) {

        // Check booked dates
        boolean hasBookedDate = bookedDateRepository.existsByVendorIdAndBookedDate(vendorId, date);

        // Check active assignments on date
        boolean hasActiveAssignment = assignmentRepository.hasActiveAssignmentOnDate(vendorId, date);

        List<Conflict> conflicts = new ArrayList<>();

        if (hasBookedDate) {
            conflicts.add(new Conflict(
                ConflictType.BOOKED_DATE,
                "Vendor has a manually booked date on " + date,
                null
            ));
        }

        if (hasActiveAssignment) {
            // Find the conflicting assignment
            List<VendorAssignment> activeAssignments = assignmentRepository
                .findByVendorIdAndStatus(vendorId, VendorAssignmentStatus.ACCEPTED);

            for (VendorAssignment assignment : activeAssignments) {
                LocalDate assignmentDate = assignment.getEvent().getInquiry().getEventDate();
                LocalDate endDate = assignment.getEvent().getInquiry().getEndDate();
                LocalDate lastDay = endDate == null ? assignmentDate : endDate;
                if (!date.isBefore(assignmentDate) && !date.isAfter(lastDay)) {
                    conflicts.add(new Conflict(
                        ConflictType.ACTIVE_ASSIGNMENT,
                        "Vendor is already assigned to " + assignment.getEvent().getName() +
                        " on " + date + " (" + assignment.getServiceCategory() + ")",
                        assignment
                    ));
                }
            }
        }

        return conflicts;
    }

    // ============ SUGGEST ALTERNATIVES ============

    /**
     * Find alternative vendors for a given category and date
     * Excludes the conflicted vendor
     */
    /** Returns eligible vendors for a category, excluding the vendor being replaced. */
    public List<AlternativeVendor> suggestAlternatives(
            String category,
            LocalDate date,
            Long excludedVendorId) {

        Set<Long> excluded = excludedVendorId == null ? Set.of() : Set.of(excludedVendorId);
        List<VendorRankingService.Ranked> ranked = rankingService.rank(category, date, excluded);
        if (ranked.isEmpty()) {
            return List.of();
        }

        return ranked.stream()
            .map(result -> {
                Vendor v = result.vendor();
                long activeCount = assignmentRepository.countActiveAndPendingByVendor(v.getId());
                double score = result.score() * 100.0;
                return new AlternativeVendor(
                    v.getId(),
                    v.getCompanyName(),
                    v.getServiceCategory(),
                    result.rating(),
                    activeCount,
                    score,
                    v.getPhone(),
                    v.getEmail()
                );
            })
            .collect(Collectors.toList());
    }

    /**
     * Suggest alternatives for a specific assignment that was declined
     */
    /** Finds event-specific alternatives after looking up a declined assignment. */
    public List<AlternativeVendor> suggestAlternativesForAssignment(Long assignmentId) {
        VendorAssignment assignment = assignmentRepository.findById(assignmentId)
            .orElseThrow(() -> new EntityNotFoundException("Assignment", assignmentId));

        LocalDate eventDate = assignment.getEvent().getInquiry().getEventDate();
        String category = assignment.getServiceCategory();
        Long declinedVendorId = assignment.getVendor().getId();

        return suggestAlternativesForEvent(category, eventDate, assignment.getEvent().getInquiry().getEndDate(),
                assignment.getEvent().getId(),
                assignment.getEvent().getInquiry().getEventType(), declinedVendorId);
    }

    /**
     * Find best alternative vendor for immediate reassignment
     */
    /** Returns the top-ranked alternative, or {@code null} when none are eligible. */
    public AlternativeVendor findBestAlternative(String category, LocalDate date, Long excludedVendorId) {
        List<AlternativeVendor> alternatives = suggestAlternatives(category, date, excludedVendorId);

        if (alternatives.isEmpty()) {
            return null;
        }

        return alternatives.get(0);
    }

    // ============ CONFLICT RESOLUTION SUGGESTIONS ============

    /**
     * Get comprehensive conflict resolution suggestions
     * Includes: conflicts found, alternatives, and next steps
     */
    /** Combines detected conflicts, event-aware alternatives, and a suggested next step. */
    public ResolutionSuggestion getResolutionSuggestion(
            Long vendorId,
            String category,
            LocalDate date,
            Long eventId) {

        List<Conflict> conflicts = getVendorConflicts(vendorId, date);
        var inquiry = eventId == null ? null : eventRepository.findById(eventId)
                .map(event -> event.getInquiry()).orElse(null);
        String eventType = inquiry == null ? null : inquiry.getEventType();
        LocalDate endDate = null;
        if (inquiry != null && inquiry.getEndDate() != null) {
            long durationDays = ChronoUnit.DAYS.between(inquiry.getEventDate(), inquiry.getEndDate());
            endDate = date.plusDays(Math.max(0, durationDays));
        }
        List<AlternativeVendor> alternatives = eventId == null
                ? suggestAlternatives(category, date, vendorId)
                : suggestAlternativesForEvent(category, date, endDate, eventId, eventType, vendorId);

        // Determine next steps
        String suggestedAction;
        if (alternatives.isEmpty()) {
            suggestedAction = "No alternatives available. Coordinator must manually resolve.";
        } else if (alternatives.size() == 1) {
            suggestedAction = "Only one alternative available. Consider reassigning to " +
                alternatives.get(0).companyName();
        } else {
            suggestedAction = "Multiple alternatives available. Top choice: " +
                alternatives.get(0).companyName() +
                " (Score: " + String.format("%.2f", alternatives.get(0).score()) + ")";
        }

        return new ResolutionSuggestion(
            vendorId,
            conflicts,
            alternatives,
            suggestedAction,
            !alternatives.isEmpty()
        );
    }

    private List<AlternativeVendor> suggestAlternativesForEvent(
            String category, LocalDate date, LocalDate endDate, Long eventId, String eventType, Long excludedVendorId) {
        return rankingService.rankForEvent(eventId, eventType, category, date, endDate).stream()
                .filter(result -> !result.vendor().getId().equals(excludedVendorId))
                .map(result -> toAlternative(result))
                .toList();
    }

    private AlternativeVendor toAlternative(VendorRankingService.Ranked result) {
        Vendor vendor = result.vendor();
        long activeCount = assignmentRepository.countActiveAndPendingByVendor(vendor.getId());
        return new AlternativeVendor(vendor.getId(), vendor.getCompanyName(), vendor.getServiceCategory(),
                result.rating(), activeCount, result.score() * 100.0, vendor.getPhone(), vendor.getEmail());
    }

    // ============ INNER CLASSES ============

    public record Conflict(
        ConflictType type,
        String description,
        VendorAssignment assignment
    ) {}

    public enum ConflictType {
        BOOKED_DATE,
        ACTIVE_ASSIGNMENT
    }

    public record AlternativeVendor(
        Long id,
        String companyName,
        String serviceCategory,
        Double rating,
        long activeAssignments,
        double score,
        String phone,
        String email
    ) {}

    public record ResolutionSuggestion(
        Long vendorId,
        List<Conflict> conflicts,
        List<AlternativeVendor> alternatives,
        String suggestedAction,
        boolean resolvable
    ) {}
}
