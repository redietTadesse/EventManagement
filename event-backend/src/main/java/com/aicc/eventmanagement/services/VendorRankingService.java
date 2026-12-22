
package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.enums.SelectionReason;
import com.aicc.eventmanagement.enums.IncidentReportStatus;
import com.aicc.eventmanagement.repositories.PostEventReportRepository;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import com.aicc.eventmanagement.util.CategoryUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Filters out unavailable vendors and ranks the rest by reviews, workload, and fair rotation. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class VendorRankingService {

    private final VendorRepository vendorRepository;
    private final VendorAssignmentRepository assignmentRepository;
    private final VendorRatingService ratingService;
    private final PostEventReportRepository reportRepository;
    private final VendorEligibilityService eligibilityService;

    private static final double W_RATING = 0.50;
    private static final double W_LOAD = 0.40;
    private static final double W_ROTATION = 0.10;

    private static final double W_TOTAL = W_RATING + W_LOAD + W_ROTATION;

    private static final int LOAD_CAP = 10;
    private static final double RATING_SCALE = 5.0;

    public record Ranked(
            Vendor vendor,
            double score,
            double ratingTerm,
            double loadTerm,
            double rotationTerm,
            double rating) {

        public double qualityScore() {
            return ratingTerm / W_RATING;
        }

        public double workloadScore() {
            return loadTerm / W_LOAD;
        }

        public double rotationScore() {
            return rotationTerm / W_ROTATION;
        }
    }

    public record ExcludedCandidate(
            Long vendorId,
            String vendorName,
            String reason) {
    }

    public record DecisionPreview(
            List<Ranked> eligible,
            List<ExcludedCandidate> excluded) {
    }

    /** The winning candidate plus the decision snapshot captured at selection time. */
    public record Selection(
            Vendor vendor,
            double score,
            SelectionReason reason,
            String reasoning) {
    }

    private record RankResult(
            List<Ranked> ranked,
            List<Map<String, Object>> excluded) {
    }

    private static final ObjectMapper SNAPSHOT_MAPPER = new ObjectMapper();

    public List<Ranked> rank(
            String category,
            LocalDate date,
            Set<Long> alreadyTried) {

        return rank(category, date, alreadyTried, null);
    }

    public List<Ranked> rank(
            String category,
            LocalDate date,
            Set<Long> alreadyTried,
            String eventType) {

        return rank(category, date, null, alreadyTried, eventType);
    }

    /** Ranks eligible candidates while excluding vendors already tried for the category. */
    public List<Ranked> rank(String category, LocalDate date, LocalDate endDate, Set<Long> alreadyTried, String eventType) {
        return evaluate(category, date, endDate, alreadyTried, null, eventType).ranked();
    }

    private RankResult evaluate(
            String category,
            LocalDate date,
            LocalDate endDate,
            Set<Long> alreadyTried,
            Long eventId,
            String eventType) {

        if (alreadyTried == null) {
            alreadyTried = Set.of();
        }

        final Set<Long> excluded = alreadyTried;

        List<String> categoryVariants = CategoryUtils.categoryVariants(category);

        if (categoryVariants.isEmpty()) {
            return new RankResult(List.of(), List.of());
        }

        List<Vendor> candidates = new ArrayList<>();
        List<Map<String, Object>> excludedVendors = new ArrayList<>();

        Set<Long> seen = new java.util.HashSet<>();

        for (Vendor vendor : vendorRepository.findByServiceCategoryIn(categoryVariants)) {

            if (!seen.add(vendor.getId())) {
                continue;
            }

            VendorEligibilityService.EligibilityResult result =
                    endDate == null
                            ? eligibilityService.evaluate(vendor, category, date, eventId, eventType, excluded)
                            : eligibilityService.evaluate(vendor, category, date, endDate, eventId, eventType, excluded);

            if (result.eligible()) {
                candidates.add(vendor);
            } else {
                excludedVendors.add(
                        excludedCandidate(vendor, result.reason())
                );
            }
        }

        if (candidates.isEmpty()) {
            return new RankResult(List.of(), excludedVendors);
        }

        List<Long> ids = candidates.stream()
                .map(Vendor::getId)
                .toList();

        Map<Long, Long> loads =
                assignmentRepository.countActiveAssignmentsByVendors(ids).stream()
                        .collect(Collectors.toMap(
                                row -> (Long) row[0],
                                row -> (Long) row[1]
                        ));

        Map<Long, Long> assignmentHistory =
                assignmentRepository.countAllAssignmentsByVendors(ids).stream()
                        .collect(Collectors.toMap(
                                row -> (Long) row[0],
                                row -> (Long) row[1]
                        ));

        Map<Long, LocalDateTime> lastOffered = new java.util.HashMap<>();
        for (Object[] row : assignmentRepository.findLastOfferTimesByVendors(ids)) {
            if (row != null && row[0] != null && row[1] != null) {
                lastOffered.put((Long) row[0], (LocalDateTime) row[1]);
            }
        }

        Map<Long, Double> ratings =
                ratingService.calculateVendorRatings(candidates);

        List<Ranked> ranked = new ArrayList<>();

        LocalDateTime incidentCutoff = LocalDateTime.now().minusMonths(6);
        for (Vendor vendor : candidates) {

            long load = loads.getOrDefault(vendor.getId(), 0L);

            double rating = ratings.getOrDefault(vendor.getId(), 0.0);
            double ratingTerm = ratingTerm(rating);

            // Deduct points for recent incidents (past 6 months).
            long recentIncidents =
                    reportRepository.findByVendorIdAndCreatedAtAfter(
                            vendor.getId(),
                            incidentCutoff
                    ).stream().filter(report -> report.getStatus() == IncidentReportStatus.CONFIRMED).count();

            double incidentPenalty = Math.min(
                    recentIncidents * 0.05,
                    0.20
            );

            ratingTerm = Math.max(
                    0,
                    ratingTerm - incidentPenalty
            );

            double loadTerm = loadTerm(load);

            double rotationTerm = rotationTerm(
                    assignmentHistory.getOrDefault(vendor.getId(), 0L)
            );

            double score = Math.round((ratingTerm + loadTerm + rotationTerm) / W_TOTAL * 1000.0) / 1000.0;

            ranked.add(
                    new Ranked(
                            vendor,
                            score,
                            ratingTerm,
                            loadTerm,
                            rotationTerm,
                            rating
                    )
            );
        }

        // Equal scores: the vendor offered work least recently goes first (never-offered first),
        // then the lowest vendor id keeps the order stable.
        ranked.sort(
                Comparator.comparingDouble(Ranked::score)
                        .reversed()
                        .thenComparing(r -> lastOffered.get(r.vendor().getId()),
                                Comparator.nullsFirst(Comparator.<LocalDateTime>naturalOrder()))
                        .thenComparing(r -> r.vendor().getId())
        );

        return new RankResult(ranked, excludedVendors);
    }

    private Map<String, Object> excludedCandidate(
            Vendor vendor,
            String reason) {

        Map<String, Object> candidate = new LinkedHashMap<>();

        candidate.put("vendorId", vendor.getId());
        candidate.put("vendorName", vendor.getCompanyName());
        candidate.put("score", null);
        candidate.put("status", "Unavailable");
        candidate.put("reason", reason);

        return candidate;
    }

    /** Ranks event candidates without retrying vendors already contacted for that service. */
    public List<Ranked> rankForEvent(
            Long eventId,
            String category,
            LocalDate date) {

        return rankForEvent(eventId, null, category, date);
    }

    public List<Ranked> rankForEvent(
            Long eventId,
            String eventType,
            String category,
            LocalDate date) {
        return rankForEvent(eventId, eventType, category, date, null);
    }

    public List<Ranked> rankForEvent(
            Long eventId, String eventType, String category, LocalDate date, LocalDate endDate) {
        Set<Long> tried = Set.copyOf(
                assignmentRepository.findTriedVendorIds(eventId, CategoryUtils.canonicalize(category))
        );

        return evaluate(
                category,
                date,
                endDate,
                tried,
                eventId,
                eventType
        ).ranked();
    }

    /** Read-only preview using the same eligibility rules and score calculation as assignment. */
    /** Shows eligible and excluded candidates without changing any assignments. */
    public DecisionPreview previewForEvent(
            Long eventId,
            String eventType,
            String category,
            LocalDate date, LocalDate endDate) {
        Set<Long> tried = Set.copyOf(
                assignmentRepository.findTriedVendorIds(eventId, CategoryUtils.canonicalize(category))
        );
        return toDecisionPreview(
                evaluate(category, date, endDate, tried, eventId, eventType)
        );
    }

    /** Read-only eligibility and ranking preview before an event record exists. */
    /** Previews the same scoring rules before an event record exists. */
    public DecisionPreview preview(
            String category,
            LocalDate date,
            LocalDate endDate, String eventType) {
        return toDecisionPreview(
                evaluate(category, date, endDate, Set.of(), null, eventType)
        );
    }

    private DecisionPreview toDecisionPreview(RankResult result) {

        List<ExcludedCandidate> excluded = result.excluded().stream()
                .map(candidate -> new ExcludedCandidate(
                        (Long) candidate.get("vendorId"),
                        (String) candidate.get("vendorName"),
                        (String) candidate.get("reason")
                ))
                .toList();

        return new DecisionPreview(
                result.ranked(),
                excluded
        );
    }

    /**
     * Rank and return the winner together with its score and the reason it won.
     */
    public Optional<Selection> select(
            String category,
            LocalDate date,
            Set<Long> alreadyTried) {

        return select(
                category,
                date,
                null,
                alreadyTried,
                null,
                null
        );
    }

    private Optional<Selection> select(
            String category,
            LocalDate date,
            LocalDate endDate,
            Set<Long> alreadyTried,
            Long eventId,
            String eventType) {

        RankResult result = evaluate(
                category,
                date,
                endDate,
                alreadyTried,
                eventId,
                eventType
        );

        List<Ranked> ranked = result.ranked();

        if (ranked.isEmpty()) {
            return Optional.empty();
        }

        boolean isReassignment =
                alreadyTried != null && !alreadyTried.isEmpty();

        Ranked winner = ranked.get(0);

        SelectionReason reason = explain(
                ranked,
                isReassignment
        );

        String reasoning = buildDecisionSnapshot(
                category,
                date,
                ranked,
                result.excluded(),
                reason
        );

        return Optional.of(
                new Selection(
                        winner.vendor(),
                        winner.score(),
                        reason,
                        reasoning
                )
        );
    }

    private String buildDecisionSnapshot(
            String category,
            LocalDate date,
            List<Ranked> ranked,
            List<Map<String, Object>> excluded,
            SelectionReason reason) {

        Ranked winner = ranked.get(0);

        List<Map<String, Object>> considered = new ArrayList<>();

        for (int index = 0; index < ranked.size(); index++) {

            Ranked candidate = ranked.get(index);

            Map<String, Object> entry = new LinkedHashMap<>();

            entry.put("vendorId", candidate.vendor().getId());
            entry.put("vendorName", candidate.vendor().getCompanyName());

            entry.put(
                    "score",
                    Math.round(candidate.score() * 1000.0) / 10.0
            );

            entry.put("normalizedScore", candidate.score());

            entry.put(
                    "qualityContribution",
                    Math.round(candidate.ratingTerm() / W_TOTAL * 1000.0) / 10.0
            );

            entry.put(
                    "workloadContribution",
                    Math.round(candidate.loadTerm() / W_TOTAL * 1000.0) / 10.0
            );

            entry.put(
                    "rotationContribution",
                    Math.round(candidate.rotationTerm() / W_TOTAL * 1000.0) / 10.0
            );

            entry.put(
                    "qualityScore",
                    Math.round(candidate.qualityScore() * 1000.0) / 10.0
            );

            entry.put(
                    "workloadScore",
                    Math.round(candidate.workloadScore() * 1000.0) / 10.0
            );

            entry.put(
                    "rotationScore",
                    Math.round(candidate.rotationScore() * 1000.0) / 10.0
            );

            entry.put("rank", index + 1);
            entry.put("status", index == 0 ? "Selected" : "Ranked");

            considered.add(entry);
        }

        Map<String, Object> snapshot = new LinkedHashMap<>();

        snapshot.put("category", category);
        snapshot.put(
                "eventDate",
                date == null ? null : date.toString()
        );

        snapshot.put("selectedVendorId", winner.vendor().getId());
        snapshot.put("selectedVendorName", winner.vendor().getCompanyName());
        snapshot.put("selectionReason", reason.name());
        snapshot.put("reasoning", reason.getLabel());
        snapshot.put("considered", considered);
        snapshot.put("excluded", excluded);

        try {
            return SNAPSHOT_MAPPER.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(
                    "Could not serialize vendor decision snapshot",
                    e
            );
        }
    }

    /** Selects a vendor and saves why it was chosen for the event. */
    public Optional<Selection> selectForEvent(
            Long eventId,
            String category,
            LocalDate date) {

        return selectForEvent(
                eventId,
                null,
                category,
                date
        );
    }

    public Optional<Selection> selectForEvent(
            Long eventId,
            String eventType,
            String category,
            LocalDate date) {
        return selectForEvent(eventId, eventType, category, date, null);
    }

    public Optional<Selection> selectForEvent(
            Long eventId, String eventType, String category, LocalDate date, LocalDate endDate) {
        Set<Long> tried = Set.copyOf(
                assignmentRepository.findTriedVendorIds(eventId, CategoryUtils.canonicalize(category))
        );
        return select(
                category,
                date,
                endDate,
                tried,
                eventId,
                eventType
        );
    }

    SelectionReason explain(
            List<Ranked> ranked,
            boolean isReassignment) {

        if (ranked.size() == 1) {
            return isReassignment
                    ? SelectionReason.ROTATION_REFRESHED
                    : SelectionReason.ONLY_CANDIDATE;
        }

        Ranked winner = ranked.get(0);
        Ranked runnerUp = ranked.get(1);

        double ratingEdge =
                winner.ratingTerm() - runnerUp.ratingTerm();

        double loadEdge =
                winner.loadTerm() - runnerUp.loadTerm();

        double rotationEdge =
                winner.rotationTerm() - runnerUp.rotationTerm();

        if (winner.score() == runnerUp.score()) {

            return SelectionReason.TIE_BREAK;
        }

        if (rotationEdge > ratingEdge
                && rotationEdge > loadEdge) {

            return SelectionReason.ROTATION_REFRESHED;
        }

        return loadEdge > ratingEdge
                ? SelectionReason.LEAST_LOADED
                : SelectionReason.TOP_RATED;
    }

    private double ratingTerm(double rating) {
        double normalized = rating / RATING_SCALE;
        return W_RATING * normalized;
    }

    private double loadTerm(long load) {
        return W_LOAD * (
                1.0 - (double) Math.min(load, LOAD_CAP) / LOAD_CAP
        );
    }

    private double rotationTerm(long historicalAssignments) {
        return W_ROTATION * (
                1.0 - (double) Math.min(historicalAssignments, LOAD_CAP) / LOAD_CAP
        );
    }
}
