package com.aicc.eventmanagement.controllers;

import com.aicc.eventmanagement.enums.IncidentType;
import com.aicc.eventmanagement.payload.PostEventReportResponse;
import com.aicc.eventmanagement.services.IncidentService;
import com.aicc.eventmanagement.services.RecordAccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Accepts client-submitted post-event incident reports and lists the reports recorded for an event.
 */
@RestController
@RequestMapping("/api/v1/events")
@RequiredArgsConstructor
public class IncidentController {

    private final IncidentService incidentService;
    private final RecordAccessService recordAccessService;

    @Data
    public static class ReportRequest {
        @NotNull(message = "Vendor ID is required")
        private Long vendorId;

        @NotNull(message = "Incident Type is required")
        private IncidentType incidentType;

        private String notes;
    }

    /** Submits a client report for the event; confirmation and rejection are handled by IncidentReviewController. */
    @PostMapping("/{id}/report")
    @PreAuthorize("hasRole('CLIENT')")
    public ResponseEntity<PostEventReportResponse> submitReport(
            @PathVariable Long id,
            @Valid @RequestBody ReportRequest request,
            @AuthenticationPrincipal UserDetails principal) {
        return ResponseEntity.ok(incidentService.submitReport(
                id, request.getVendorId(), request.getIncidentType(), request.getNotes(), principal.getUsername()));
    }

    /** Lists every incident report recorded for the event for its owning client and staff. */
    @GetMapping("/{id}/reports")
    @PreAuthorize("hasAnyRole('CLIENT','COORDINATOR','ADMIN')")
    public ResponseEntity<List<PostEventReportResponse>> reports(
            @PathVariable Long id,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireEventAccess(id, principal.getUsername());
        return ResponseEntity.ok(incidentService.getEventReports(id));
    }
}
