package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.repositories.VendorBookedDateRepository;
import com.aicc.eventmanagement.util.CategoryUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Set;

/** The single rule evaluator used before a vendor can be offered or assigned. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class VendorEligibilityService {

    private final VendorBookedDateRepository bookedDateRepository;
    private final VendorAssignmentRepository assignmentRepository;
    private final UserRepository userRepository;

    @Value("${app.vendor.identity-verification-required:false}")
    private boolean identityVerificationRequired;

    public boolean isIdentityVerificationRequired() {
        return identityVerificationRequired;
    }

    /** Evaluates a single-day offer using category, account, insurance, and availability rules. */
    public EligibilityResult evaluate(Vendor vendor, String category, LocalDate eventDate,
                                     Long eventId, String eventType, Set<Long> excludedVendorIds) {
        return evaluate(vendor, category, eventDate, null, eventId, eventType, excludedVendorIds);
    }

    /** Evaluates eligibility across every day in a multi-day event window. */
    public EligibilityResult evaluate(Vendor vendor, String category, LocalDate eventDate, LocalDate endDate,
                                     Long eventId, String eventType, Set<Long> excludedVendorIds) {
        return evaluate(vendor, category, eventDate, endDate, eventId, eventType, excludedVendorIds, false);
    }

    EligibilityResult evaluate(Vendor vendor, String category, LocalDate eventDate, LocalDate endDate,
                               Long eventId, String eventType, Set<Long> excludedVendorIds,
                               boolean reconfirmation) {
        if (vendor == null) return ineligible("VENDOR_NOT_FOUND", "Vendor does not exist");
        if (eventDate == null) return ineligible("INVALID_EVENT_DATE", "Event date is required");
        LocalDate lastDay = endDate == null ? eventDate : endDate;
        if (lastDay.isBefore(eventDate)) return ineligible("INVALID_EVENT_DATE", "End date is before the event start");
        boolean singleDay = eventDate.equals(lastDay);
        if (!vendor.isActive()) return ineligible("VENDOR_INACTIVE", "Vendor is inactive");

        String required = CategoryUtils.canonicalize(category);
        String offered = CategoryUtils.canonicalize(vendor.getServiceCategory());
        if (!CategoryUtils.isKnownCategory(required) || !required.equals(offered)) {
            return ineligible("VENDOR_CATEGORY_MISMATCH", "Vendor does not offer the requested service category");
        }
        // Category-only browsing has no event type. Apply the in-house policy
        // when checking a specific event, rather than hiding all caterers.
        if ("catering".equals(required)
                && (eventId != null || (eventType != null && !eventType.isBlank()))
                && !"wedding".equals(CategoryUtils.normalizeEventType(eventType))) {
            return ineligible("INTERNAL_CATERING", "Catering is an in-house service for non-wedding events");
        }
        if (excludedVendorIds != null && excludedVendorIds.contains(vendor.getId())) {
            return ineligible("VENDOR_ALREADY_TRIED", "Vendor already declined or received this service for the event");
        }
        if (identityVerificationRequired && !reconfirmation
                && (vendor.getUserId() == null || !userRepository.existsByIdAndRoleAndIsActiveTrueAndFaydaSandboxVerifiedAtIsNotNull(
                        vendor.getUserId(), Role.VENDOR))) {
            return ineligible("VENDOR_IDENTITY_UNVERIFIED", "Fayda sandbox verification is required for new assignments.");
        }

        // Missing expiry is allowed by the confirmed prototype policy. A recorded
        // expiry must be strictly after the event date to cover the full event day.
        if (vendor.getInsuranceExpiryDate() != null
                && !vendor.getInsuranceExpiryDate().isAfter(lastDay)) {
            return ineligible("VENDOR_INSURANCE_INVALID", "Insurance does not cover the full event");
        }
        boolean booked = singleDay
                ? bookedDateRepository.existsByVendorIdAndBookedDate(vendor.getId(), eventDate)
                : bookedDateRepository.existsByVendorIdAndBookedDateBetween(vendor.getId(), eventDate, lastDay);
        if (booked) {
            return ineligible("VENDOR_UNAVAILABLE", "Vendor has a booked date during the event");
        }

        boolean hasConflict;
        if (!singleDay) {
            hasConflict = assignmentRepository.hasConflictingAssignmentInWindow(vendor.getId(), eventDate, lastDay, eventId);
        } else if (eventId == null) {
            hasConflict = assignmentRepository.hasConflictingAssignmentOnDate(vendor.getId(), eventDate);
        } else {
            hasConflict = assignmentRepository.hasConflictingAssignmentOnDateExcludingEvent(vendor.getId(), eventDate, eventId);
        }
        if (hasConflict) {
            return ineligible("VENDOR_UNAVAILABLE", "Vendor has a conflicting pending or accepted assignment");
        }
        return new EligibilityResult(true, null, null);
    }

    private EligibilityResult ineligible(String code, String reason) {
        return new EligibilityResult(false, code, reason);
    }

    public record EligibilityResult(boolean eligible, String code, String reason) { }
}
