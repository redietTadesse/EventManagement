package com.aicc.eventmanagement.controllers;

import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.entities.VendorAssignment;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.payload.AvailabilityGridResponse;
import com.aicc.eventmanagement.payload.CreateVendorRequest;
import com.aicc.eventmanagement.payload.UpdateVendorRequest;
import com.aicc.eventmanagement.payload.PostEventReportResponse;
import com.aicc.eventmanagement.payload.VendorAssignmentResponse;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.services.AvailabilityService;
import com.aicc.eventmanagement.services.ConflictResolutionService;
import com.aicc.eventmanagement.services.ConflictResolutionService.AlternativeVendor;
import com.aicc.eventmanagement.services.ConflictResolutionService.ResolutionSuggestion;
import com.aicc.eventmanagement.services.VendorRatingService;
import com.aicc.eventmanagement.services.VendorRatingService.RatingStats;
import com.aicc.eventmanagement.services.VendorService;
import com.aicc.eventmanagement.util.CategoryUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/vendors")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Vendor Management", description = "Endpoints for managing vendors")
public class VendorController {

    private final AvailabilityService availabilityService;
    private final VendorService vendorService;
    private final VendorRatingService ratingService;
    private final ConflictResolutionService conflictService;
    private final UserRepository userRepository;

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Create a new vendor")
    public ResponseEntity<Vendor> createVendor(
            @Valid @RequestBody CreateVendorRequest request) {
        log.info("Creating vendor with username: {}", request.getUsername());
        Vendor createdVendor = vendorService.createVendor(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(createdVendor);
    }

// =========================================================
// SERVICE CATEGORIES
// =========================================================

    @GetMapping("/service-categories")
    @Operation(summary = "Get canonical vendor service categories")
    public ResponseEntity<List<String>> getServiceCategories(
            @RequestParam(required = false) String eventType) {
        return ResponseEntity.ok(eventType == null || eventType.isBlank()
                ? CategoryUtils.allCategories()
                : CategoryUtils.categoriesForEventType(eventType));
    }

// =========================================================
// AVAILABILITY
// =========================================================

    @GetMapping("/availability-grid")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get availability grid for vendors")
    public ResponseEntity<AvailabilityGridResponse> getAvailabilityGrid(
            @RequestParam String category,
            @RequestParam(defaultValue = "30") int daysAhead) {
        log.info("Fetching availability grid for category: {}, daysAhead: {}",
                category, daysAhead);
        return ResponseEntity.ok(
                availabilityService.getAvailabilityGrid(category, daysAhead));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN', 'CLIENT')")
    @Operation(summary = "Get all vendors")
    public ResponseEntity<List<Vendor>> getAllVendors() {
        return ResponseEntity.ok(vendorService.getAllVendors());
    }

// =========================================================
// UPDATE VENDOR
// =========================================================

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update a vendor")
    public ResponseEntity<Vendor> updateVendor(
            @PathVariable Long id,
            @Valid @RequestBody UpdateVendorRequest request) {
        return ResponseEntity.ok(vendorService.updateVendor(id, request));
    }

// =========================================================
// GET ACTIVE VENDORS
// =========================================================

    @GetMapping("/active")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get all active vendors")
    public ResponseEntity<List<Vendor>> getActiveVendors() {
        return ResponseEntity.ok(vendorService.getActiveVendors());
    }

    @GetMapping("/terminated")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Get all terminated vendors")
    public ResponseEntity<List<Vendor>> getTerminatedVendors() {
        return ResponseEntity.ok(vendorService.getTerminatedVendors());
    }

    @PostMapping("/{id}/reactivate")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Reactivate a terminated vendor (requires fewer than 3 confirmed strikes)")
    public ResponseEntity<Vendor> reactivateVendor(@PathVariable Long id) {
        return ResponseEntity.ok(vendorService.reactivateVendor(id));
    }

    @GetMapping("/{id}/strikes")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Get confirmed no-show strikes for a vendor")
    public ResponseEntity<List<PostEventReportResponse>> getVendorStrikes(@PathVariable Long id) {
        return ResponseEntity.ok(vendorService.getConfirmedStrikesForVendor(id));
    }

    @PostMapping("/{id}/strikes/{reportId}/revoke")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Revoke a single confirmed no-show strike")
    public ResponseEntity<Void> revokeStrike(@PathVariable Long id, @PathVariable Long reportId) {
        vendorService.revokeStrike(id, reportId);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('VENDOR')")
    @Operation(summary = "Get the authenticated vendor's profile")
    public ResponseEntity<Vendor> getMyProfile(
            @AuthenticationPrincipal UserDetails principal) {
        Vendor vendor = vendorService.getVendorByUser(principal.getUsername());
        return ResponseEntity.ok(vendor);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN', 'CLIENT')")
    @Operation(summary = "Get vendor by ID")
    public ResponseEntity<Vendor> getVendorById(@PathVariable Long id) {
        return ResponseEntity.ok(vendorService.getVendorById(id));
    }

    @GetMapping("/category/{category}")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get vendors by service category")
    public ResponseEntity<List<Vendor>> getVendorsByCategory(
            @PathVariable String category) {
        return ResponseEntity.ok(vendorService.getVendorsByCategory(category));
    }

    @GetMapping("/search")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Search vendors by company name")
    public ResponseEntity<List<Vendor>> searchVendors(@RequestParam String name) {
        return ResponseEntity.ok(vendorService.searchVendorsByName(name));
    }

    @GetMapping("/available")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get available vendors by category and date")
    public ResponseEntity<List<Vendor>> getAvailableVendors(
            @RequestParam String category,
            @RequestParam
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate date) {
        return ResponseEntity.ok(vendorService.findAvailableVendors(category, date));
    }

    @GetMapping("/{id}/assignments")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN', 'VENDOR')")
    @Operation(summary = "Get all assignments for a vendor")
    public ResponseEntity<List<VendorAssignmentResponse>> getVendorAssignments(
            @PathVariable Long id,
            @AuthenticationPrincipal UserDetails principal) {
        if (hasRole(principal, Role.VENDOR)
                && !isVendorIdMatch(id, principal)) {
            throw new BusinessException(
                    "You can only view your own assignments",
                    "ACCESS_DENIED");
        }
        List<VendorAssignment> assignments = vendorService.getAssignmentsByVendor(id);
        return ResponseEntity.ok(
                assignments.stream()
                        .map(VendorAssignmentResponse::from)
                        .collect(Collectors.toList()));
    }

    @GetMapping("/{id}/pending")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN', 'VENDOR')")
    @Operation(summary = "Get pending assignments for a vendor")
    public ResponseEntity<List<VendorAssignmentResponse>> getPendingAssignments(
            @PathVariable Long id,
            @AuthenticationPrincipal UserDetails principal) {
        if (hasRole(principal, Role.VENDOR)
                && !isVendorIdMatch(id, principal)) {
            throw new BusinessException(
                    "You can only view your own pending assignments",
                    "ACCESS_DENIED");
        }
        List<VendorAssignment> assignments = vendorService.getPendingAssignmentsForVendor(id);
        return ResponseEntity.ok(
                assignments.stream()
                        .map(VendorAssignmentResponse::from)
                        .collect(Collectors.toList()));
    }

    @GetMapping("/{id}/load")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get active assignment count for a vendor")
    public ResponseEntity<Long> getVendorLoad(@PathVariable Long id) {
        return ResponseEntity.ok(vendorService.countActiveAssignmentsForVendor(id));
    }

    @PostMapping("/{id}/booked-dates")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Add a booked date for a vendor")
    public ResponseEntity<Void> addBookedDate(
            @PathVariable Long id,
            @RequestParam
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate date) {
        vendorService.addBookedDate(id, date);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/{id}/booked-dates")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Remove a booked date for a vendor")
    public ResponseEntity<Void> removeBookedDate(
            @PathVariable Long id,
            @RequestParam
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate date) {
        vendorService.removeBookedDate(id, date);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/{id}/rating")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get vendor rating")
    public ResponseEntity<Double> getVendorRating(@PathVariable Long id) {
        return ResponseEntity.ok(ratingService.calculateVendorRating(id));
    }

    @GetMapping("/{id}/rating/stats")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get vendor rating statistics")
    public ResponseEntity<RatingStats> getVendorRatingStats(@PathVariable Long id) {
        return ResponseEntity.ok(ratingService.getVendorRatingStats(id));
    }

    @GetMapping("/{id}/conflicts")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get conflicts for a vendor on a date")
    public ResponseEntity<List<ConflictResolutionService.Conflict>> getConflicts(
            @PathVariable Long id,
            @RequestParam
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate date) {
        return ResponseEntity.ok(conflictService.getVendorConflicts(id, date));
    }

    @GetMapping("/alternatives")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Find alternative vendors for a category and date")
    public ResponseEntity<List<AlternativeVendor>> getAlternatives(
            @RequestParam String category,
            @RequestParam
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate date,
            @RequestParam(required = false) Long excludeVendorId) {
        return ResponseEntity.ok(
                conflictService.suggestAlternatives(category, date, excludeVendorId));
    }

    @GetMapping("/assignments/{assignmentId}/alternatives")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Find alternative vendors for a declined assignment")
    public ResponseEntity<List<AlternativeVendor>> getAlternativesForAssignment(
            @PathVariable Long assignmentId) {
        return ResponseEntity.ok(
                conflictService.suggestAlternativesForAssignment(assignmentId));
    }

    @GetMapping("/resolution-suggestion")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Get comprehensive resolution suggestion for a vendor conflict")
    public ResponseEntity<ResolutionSuggestion> getResolutionSuggestion(
            @RequestParam Long vendorId,
            @RequestParam String category,
            @RequestParam
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate date,
            @RequestParam(required = false) Long eventId) {
        return ResponseEntity.ok(
                conflictService.getResolutionSuggestion(vendorId, category, date, eventId));
    }

    @PostMapping("/recalculate-ratings")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Recalculate ratings for all vendors")
    public ResponseEntity<Void> recalculateAllRatings() {
        ratingService.recalculateAllVendorRatings();
        return ResponseEntity.ok().build();
    }

    private boolean hasRole(UserDetails principal, Role role) {
        if (principal == null) return false;
        return principal.getAuthorities().stream()
                .anyMatch(authority ->
                        authority.getAuthority().equals("ROLE_" + role.name()));
    }

    private boolean isVendorIdMatch(Long vendorId, UserDetails principal) {
        if (principal == null) return false;
        try {
            User user = userRepository
                    .findByUsername(principal.getUsername())
                    .orElse(null);
            if (user != null) {
                Vendor vendor = vendorService.getVendorByUser(principal.getUsername());
                return vendor != null && vendor.getId().equals(vendorId);
            }
        } catch (Exception e) {
            log.debug("Failed to resolve vendor for user: {}", principal.getUsername());
        }
        return false;
    }
}