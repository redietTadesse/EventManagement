package com.aicc.eventmanagement.controllers;

import com.aicc.eventmanagement.entities.VendorApplication;
import com.aicc.eventmanagement.enums.VendorApplicationStatus;
import com.aicc.eventmanagement.payload.ReviewVendorApplicationRequest;
import com.aicc.eventmanagement.payload.VendorApplicationResponse;
import com.aicc.eventmanagement.payload.VendorApplyRequest;
import com.aicc.eventmanagement.payload.VendorApplyResponse;
import com.aicc.eventmanagement.services.VendorApplicationService;
import com.aicc.eventmanagement.services.FaydaSandboxService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Accepts vendor applications and lets administrators review them. Only application submission is public;
 * the application list, details, approval, and rejection require an administrator.
 */
@RestController
@RequestMapping("/api/v1/vendor-applications")
@RequiredArgsConstructor
public class VendorApplicationController {

    private final VendorApplicationService applicationService;
    private final FaydaSandboxService fayda;

    public record FaydaStartRequest(@NotBlank @Email @Size(max = 100) String email) {}

    @PostMapping("/fayda/start")
    public FaydaSandboxService.Journey startFayda(@Valid @RequestBody FaydaStartRequest request) {
        return fayda.begin(request.email().trim().toLowerCase(Locale.ROOT));
    }

    /** Accepts public applications; Fayda start is public, while review endpoints require an administrator. */
    @PostMapping
    public ResponseEntity<VendorApplyResponse> apply(@Valid @RequestBody VendorApplyRequest request) {
        Instant faydaVerifiedAt = null;
        if (request.getFayda() != null) {
            fayda.verify(request.getEmail().trim().toLowerCase(Locale.ROOT),
                    request.getFayda().code(), request.getFayda().state(), request.getFayda().ticket());
            faydaVerifiedAt = Instant.now();
        }
        VendorApplication saved = applicationService.submit(request, faydaVerifiedAt);
        return ResponseEntity.ok(new VendorApplyResponse(
                "Application received. Bring your business documents to the AICC office for verification. "
                        + "You can sign in once an administrator approves your application.",
                saved.getCompanyName(),
                saved.getUsername()));
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<List<VendorApplicationResponse>> list(
            @RequestParam(required = false) VendorApplicationStatus status) {
        return ResponseEntity.ok(applicationService.list(status).stream()
                .map(VendorApplicationResponse::from)
                .toList());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<VendorApplicationResponse> get(@PathVariable Long id) {
        return ResponseEntity.ok(VendorApplicationResponse.from(applicationService.get(id)));
    }

    /** Approves the application and attributes the review to the authenticated administrator. */
    @PostMapping("/{id}/approve")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<VendorApplicationResponse> approve(
            @PathVariable Long id,
            @Valid @RequestBody(required = false) ReviewVendorApplicationRequest request,
            @AuthenticationPrincipal UserDetails principal) {
        String note = request == null ? null : request.getNote();
        boolean documentsVerified = request != null && Boolean.TRUE.equals(request.getDocumentsVerified());
        return ResponseEntity.ok(VendorApplicationResponse.from(
                applicationService.approve(id, note, documentsVerified, principal.getUsername())));
    }

    /** Rejects the application and attributes the review to the authenticated administrator. */
    @PostMapping("/{id}/reject")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<VendorApplicationResponse> reject(
            @PathVariable Long id,
            @Valid @RequestBody(required = false) ReviewVendorApplicationRequest request,
            @AuthenticationPrincipal UserDetails principal) {
        String note = request == null ? null : request.getNote();
        return ResponseEntity.ok(VendorApplicationResponse.from(
                applicationService.reject(id, note, principal.getUsername())));
    }
}
