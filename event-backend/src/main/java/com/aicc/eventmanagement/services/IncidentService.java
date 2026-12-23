package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.PostEventReport;
import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.IncidentReportStatus;
import com.aicc.eventmanagement.enums.IncidentType;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.payload.PostEventReportResponse;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.PostEventReportRepository;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/** Records post-event vendor incidents and applies reviewed no-show penalties. */
@Service
@RequiredArgsConstructor
@Slf4j
public class IncidentService {

    private final PostEventReportRepository reportRepository;
    private final EventRepository eventRepository;
    private final VendorRepository vendorRepository;
    private final VendorAssignmentRepository assignmentRepository;
    private final RecordAccessService recordAccess;

    /** Submits a client report for coordinator review without applying a strike yet. */
    @Transactional
    public PostEventReportResponse submitReport(Long eventId, Long vendorId, IncidentType type,
                                                String notes, String username) {
        recordAccess.requireEventClientOwner(eventId, username);
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new EntityNotFoundException("Event", eventId));

        if (event.getStatus() != EventStatus.COMPLETED) {
            throw new BusinessException(
                    "Reports can only be filed after the event is COMPLETED",
                    "INVALID_STATE");
        }

        Vendor vendor = vendorRepository.findById(vendorId)
                .orElseThrow(() -> new EntityNotFoundException("Vendor", vendorId));

        boolean assigned = assignmentRepository.findByEventId(eventId).stream()
                .anyMatch(a -> a.getVendor() != null
                        && a.getVendor().getId().equals(vendorId));
        if (!assigned) {
            throw new BusinessException(
                    "Vendor was not assigned to this event", "INVALID_STATE");
        }

        if (reportRepository.existsByEventIdAndVendorIdAndIncidentTypeAndStatus(
                eventId, vendorId, type, IncidentReportStatus.PENDING)) {
            throw new BusinessException(
                    "A report for this vendor is already awaiting coordinator review",
                    "DUPLICATE_REPORT");
        }

        int penalty = (type == IncidentType.NO_SHOW) ? 20
                : (type == IncidentType.DAMAGE ? 15 : 5);

        PostEventReport report = PostEventReport.builder()
                .event(event)
                .vendor(vendor)
                .incidentType(type)
                .notes(notes)
                .scorePenalty(penalty)
                .status(IncidentReportStatus.PENDING)
                .source("CLIENT_REPORT")
                .build();

        PostEventReport saved = reportRepository.save(report);
        log.info("Incident report PENDING review: event={} vendor={} type={}",
                eventId, vendorId, type);
        return PostEventReportResponse.from(saved);
    }

    @Transactional
    public PostEventReportResponse submitCoordinatorReport(Long eventId, Long vendorId,
                                                           IncidentType type, String notes,
                                                           Long coordinatorId) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new EntityNotFoundException("Event", eventId));

        if (event.getStatus() != EventStatus.COMPLETED) {
            throw new BusinessException(
                    "Coordinator reports can only be filed for COMPLETED events",
                    "INVALID_STATE");
        }

        Vendor vendor = vendorRepository.findById(vendorId)
                .orElseThrow(() -> new EntityNotFoundException("Vendor", vendorId));

        boolean assigned = assignmentRepository.findByEventId(eventId).stream()
                .anyMatch(a -> a.getVendor() != null
                        && a.getVendor().getId().equals(vendorId));
        if (!assigned) {
            throw new BusinessException(
                    "Vendor was not assigned to this event", "INVALID_STATE");
        }

        if (reportRepository.existsByEventIdAndVendorIdAndIncidentType(
                eventId, vendorId, type)) {
            throw new BusinessException(
                    "A report for this vendor and incident type already exists",
                    "DUPLICATE_REPORT");
        }

        int penalty = (type == IncidentType.NO_SHOW) ? 20
                : (type == IncidentType.DAMAGE ? 15 : 5);

        PostEventReport report = PostEventReport.builder()
                .event(event)
                .vendor(vendor)
                .incidentType(type)
                .notes(notes)
                .scorePenalty(penalty)
                .status(IncidentReportStatus.CONFIRMED)
                .source("COORDINATOR_REPORT")
                .reviewedBy(coordinatorId)
                .reviewedAt(LocalDateTime.now())
                .build();

        PostEventReport saved = reportRepository.save(report);
        log.info("Coordinator report CONFIRMED: event={} vendor={} type={} by coordinator={}",
                eventId, vendorId, type, coordinatorId);

        applyStrikeIfNoShow(saved);

        return PostEventReportResponse.from(saved);
    }

    /** Confirms a pending report and applies the no-show threshold when relevant. */
    @Transactional
    public PostEventReportResponse confirmReport(Long reportId, Long coordinatorId) {
        PostEventReport report = reportRepository.findById(reportId)
                .orElseThrow(() -> new EntityNotFoundException("PostEventReport", reportId));

        if (report.getStatus() != IncidentReportStatus.PENDING) {
            throw new BusinessException("Report already reviewed", "INVALID_STATE");
        }

        report.setStatus(IncidentReportStatus.CONFIRMED);
        report.setReviewedBy(coordinatorId);
        report.setReviewedAt(LocalDateTime.now());
        PostEventReport saved = reportRepository.save(report);

        applyStrikeIfNoShow(saved);

        return PostEventReportResponse.from(saved);
    }

    /** Rejects a pending report and records who reviewed it and why. */
    @Transactional
    public PostEventReportResponse rejectReport(Long reportId, Long coordinatorId, String reason) {
        PostEventReport report = reportRepository.findById(reportId)
                .orElseThrow(() -> new EntityNotFoundException("PostEventReport", reportId));

        if (report.getStatus() != IncidentReportStatus.PENDING) {
            throw new BusinessException("Report already reviewed", "INVALID_STATE");
        }

        report.setStatus(IncidentReportStatus.REJECTED);
        report.setReviewedBy(coordinatorId);
        report.setReviewedAt(LocalDateTime.now());
        report.setReviewNotes(reason);

        PostEventReport saved = reportRepository.save(report);
        log.info("Incident report {} REJECTED by coordinator {} ({})",
                reportId, coordinatorId, reason);
        return PostEventReportResponse.from(saved);
    }

    /** Lists incident reports for staff, newest first, with an optional status filter. */
    @Transactional(readOnly = true)
    public List<PostEventReportResponse> getReports(IncidentReportStatus status) {
        List<PostEventReport> rows = status == null
                ? reportRepository.findAllByOrderByCreatedAtDesc()
                : reportRepository.findByStatusOrderByCreatedAtDesc(status);
        return rows.stream().map(PostEventReportResponse::from).toList();
    }

    /** Lists the incident reports recorded for one event, newest first. */
    @Transactional(readOnly = true)
    public List<PostEventReportResponse> getEventReports(Long eventId) {
        if (!eventRepository.existsById(eventId)) {
            throw new EntityNotFoundException("Event", eventId);
        }
        return reportRepository.findByEventIdOrderByCreatedAtDesc(eventId)
                .stream().map(PostEventReportResponse::from).toList();
    }

    /** Lists reports awaiting coordinator review, oldest first. */
    @Transactional(readOnly = true)
    public List<PostEventReportResponse> getPendingReports() {
        return reportRepository.findByStatusOrderByCreatedAtAsc(IncidentReportStatus.PENDING)
                .stream()
                .map(PostEventReportResponse::from)
                .toList();
    }

    /** Returns the number of reports currently awaiting review. */
    @Transactional(readOnly = true)
    public long countPendingReports() {
        return reportRepository.findByStatusOrderByCreatedAtAsc(IncidentReportStatus.PENDING).size();
    }

    /**
     * When a vendor accumulates 3+ confirmed no-shows, terminate them by setting
     * flagged_for_deactivation = true AND is_active = false on the vendor entity.
     *
     * The linked user account is intentionally NOT deactivated. Terminated vendors
     * must still be able to log in to see the termination notice and contact the
     * administrator to appeal. Every assignment-related action they attempt will be
     * rejected by VendorEligibilityService (which checks isActive/flaggedForDeactivation),
     * so they can view their data but cannot participate in any workflow.
     *
     * Idempotent: calling on an already-terminated vendor re-enforces the invariant.
     */
    private void applyStrikeIfNoShow(PostEventReport report) {
        if (report.getIncidentType() != IncidentType.NO_SHOW) return;

        Vendor vendor = report.getVendor();
        long confirmedNoShows = reportRepository.countByVendorIdAndIncidentTypeAndStatus(
                vendor.getId(),
                IncidentType.NO_SHOW,
                IncidentReportStatus.CONFIRMED);

        if (confirmedNoShows >= 3) {
            boolean wasConsistent = vendor.isFlaggedForDeactivation() && !vendor.isActive();

            vendor.setFlaggedForDeactivation(true);
            vendor.setActive(false);
            vendorRepository.save(vendor);

            if (!wasConsistent) {
                log.warn("🚨 VENDOR {} TERMINATED ({} confirmed no-shows)",
                        vendor.getCompanyName(), confirmedNoShows);
            }
        }
    }
}