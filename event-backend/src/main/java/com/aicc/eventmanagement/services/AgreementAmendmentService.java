package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.AgreementAmendment;
import com.aicc.eventmanagement.entities.AppNotification;
import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.Venue;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.repositories.AgreementAmendmentRepository;
import com.aicc.eventmanagement.repositories.BookingAgreementRepository;
import com.aicc.eventmanagement.repositories.InquiryRepository;
import com.aicc.eventmanagement.services.BookingAgreementService.Terms;
import com.aicc.eventmanagement.util.VenueBookingWindow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Collects new signatures when a booked event moves to another date or venue. The booking itself is
 * already protected by the date change; this records both parties' agreement to the new terms and keeps
 * the original agreement and every earlier update as history.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class AgreementAmendmentService {
    private final AgreementAmendmentRepository amendments;
    private final BookingAgreementRepository agreements;
    private final InquiryRepository inquiries;
    private final BookingAgreementService bookings;
    private final VenueService venues;
    private final NotificationService notifications;

    public record View(Long id, int number, String changeType, String state, Terms previousTerms, Terms terms,
                       String revision, Instant createdAt, String clientSignature, Instant clientSignedAt,
                       byte[] clientSignatureImage, String coordinatorSignature, Instant coordinatorSignedAt,
                       byte[] coordinatorSignatureImage, boolean canSign, String savedSigningName,
                       byte[] savedSignatureImage) {}

    /** Adds an updated agreement after a booked date or venue changes. Runs in the caller's transaction. */
    public void recordChange(Event event, String changeType) {
        Inquiry inquiry = event.getInquiry();
        if (inquiry == null) return;
        // Events created before signed agreements existed have no terms to amend.
        var original = agreements.findById(inquiry.getId()).orElse(null);
        if (original == null || original.getVerifiedAt() == null) return;

        bookings.lock(inquiry.getId());
        List<AgreementAmendment> earlier = amendments.findByInquiryIdOrderByAmendmentNumberAsc(inquiry.getId());
        String signed = earlier.stream().filter(AgreementAmendment::isSigned).reduce((first, second) -> second)
                .map(AgreementAmendment::getTermsSnapshot).orElse(original.getTermsSnapshot());
        Instant now = Instant.now();
        earlier.stream().filter(item -> !item.isSigned() && item.getSupersededAt() == null)
                .forEach(item -> item.setSupersededAt(now));

        String updated = bookings.encode(termsFor(event, inquiry, bookings.decode(signed)));
        // Moving back to the terms both parties already signed needs no new signature.
        if (updated.equals(signed)) return;

        AgreementAmendment amendment = new AgreementAmendment();
        amendment.setInquiryId(inquiry.getId());
        amendment.setEventId(event.getId());
        amendment.setAmendmentNumber(earlier.size() + 1);
        amendment.setChangeType(changeType);
        amendment.setPreviousTerms(signed);
        amendment.setTermsSnapshot(updated);
        amendment.setCreatedAt(now);
        amendments.save(amendment);

        String title = "Sign your updated booking agreement";
        String message = event.getName() + " changed after booking. Open the request to review the updated terms and sign them.";
        notifications.notifyUser(inquiry.getClientId(), AppNotification.Destination.CLIENT_INQUIRY,
                inquiry.getId(), title, message);
        if (inquiry.getCoordinator() != null) {
            notifications.notifyUser(inquiry.getCoordinator().getId(), AppNotification.Destination.COORDINATOR_INQUIRY,
                    inquiry.getId(), title, message);
        }
    }

    /** Lists every updated agreement for the client or the assigned coordinator. */
    @Transactional(readOnly = true)
    public List<View> list(Long inquiryId, String username) {
        Inquiry inquiry = inquiries.findById(inquiryId)
                .orElseThrow(() -> new EntityNotFoundException("Inquiry", inquiryId));
        User user = bookings.authorized(inquiry, username);
        return amendments.findByInquiryIdOrderByAmendmentNumberAsc(inquiryId).stream()
                .map(item -> view(inquiry, user, item)).toList();
    }

    /** Records one party's signature on the exact terms they reviewed. */
    public View sign(Long inquiryId, Long amendmentId, String username, String signature, String revision,
                     boolean rememberName, String image, boolean rememberImage) {
        Inquiry inquiry = bookings.lock(inquiryId);
        User user = bookings.authorized(inquiry, username);
        AgreementAmendment amendment = amendments.findByIdAndInquiryId(amendmentId, inquiryId)
                .orElseThrow(() -> new EntityNotFoundException("Updated agreement", amendmentId));
        if (amendment.getSupersededAt() != null) {
            throw error("This update was replaced by a newer one. Refresh and review the current terms.");
        }
        if (isClosed(inquiry)) throw error("This event is closed, so its agreement can no longer be signed.");
        if (!Objects.equals(revision, BookingAgreementService.revision(amendment.getTermsSnapshot()))) {
            throw error("The terms changed. Refresh and review them before signing.");
        }
        String name = signature == null ? "" : signature.strip();
        if (name.length() < 2 || name.length() > 120) throw error("Enter your full name to sign.");

        boolean client = user.getRole() == Role.CLIENT;
        if ((client ? amendment.getClientSignedAt() : amendment.getCoordinatorSignedAt()) == null) {
            byte[] signatureImage = bookings.signaturePng(image);
            if (client) {
                amendment.setClientSignature(name);
                amendment.setClientSignatureImage(signatureImage);
                amendment.setClientSignedAt(Instant.now());
            } else {
                amendment.setCoordinatorSignature(name);
                amendment.setCoordinatorSignatureImage(signatureImage);
                amendment.setCoordinatorSignedBy(user.getId());
                amendment.setCoordinatorSignedAt(Instant.now());
            }
            if (rememberName) user.setSavedSigningName(name);
            if (rememberImage && signatureImage != null) user.setSavedSignatureImage(signatureImage);
            amendments.save(amendment);
            notifyAfterSigning(inquiry, amendment, client);
        }
        return view(inquiry, user, amendment);
    }

    private void notifyAfterSigning(Inquiry inquiry, AgreementAmendment amendment, boolean client) {
        String title = amendment.isSigned() ? "Updated booking agreement signed"
                : client ? "Client signed the updated agreement" : "AICC signed the updated agreement";
        String message = amendment.isSigned() ? "Both parties signed the updated terms for " + inquiry.getEventName() + "."
                : "Open the request to review and sign the updated terms for " + inquiry.getEventName() + ".";
        if (!client || amendment.isSigned()) {
            notifications.notifyUser(inquiry.getClientId(), AppNotification.Destination.CLIENT_INQUIRY,
                    inquiry.getId(), title, message);
        }
        if (inquiry.getCoordinator() != null && (client || amendment.isSigned())) {
            notifications.notifyUser(inquiry.getCoordinator().getId(), AppNotification.Destination.COORDINATOR_INQUIRY,
                    inquiry.getId(), title, message);
        }
    }

    private Terms termsFor(Event event, Inquiry inquiry, Terms base) {
        Long venueId = event.getVenueId() == null ? base.venueId() : event.getVenueId();
        Venue venue = venues.getById(venueId);
        var end = inquiry.getEndDate() == null ? inquiry.getEventDate() : inquiry.getEndDate();
        var window = VenueBookingWindow.forEvent(inquiry.getEventType(), inquiry.getEventDate(), end,
                venue.getSetupBufferDays(), venue.getTeardownBufferDays());
        boolean sameVenue = venueId.equals(base.venueId());
        return new Terms(base.proposalNumber(), base.client(), base.eventType(), inquiry.getEventDate(), end,
                base.attendees(), venueId, sameVenue ? base.venue() : venue.getName(),
                sameVenue ? base.venueDetails() : event.getVenueDetails(), window.from(), window.through(),
                base.totalEtb(), base.services(), base.proposalTerms(), base.eventName(), base.tableSetup());
    }

    private View view(Inquiry inquiry, User user, AgreementAmendment item) {
        boolean client = user.getRole() == Role.CLIENT;
        String state = item.isSigned() ? "SIGNED" : item.getSupersededAt() != null ? "SUPERSEDED"
                : isClosed(inquiry) ? "CLOSED" : "AWAITING_SIGNATURES";
        boolean canSign = state.equals("AWAITING_SIGNATURES")
                && (client ? item.getClientSignedAt() : item.getCoordinatorSignedAt()) == null;
        return new View(item.getId(), item.getAmendmentNumber(), item.getChangeType(), state,
                bookings.decode(item.getPreviousTerms()), bookings.decode(item.getTermsSnapshot()),
                BookingAgreementService.revision(item.getTermsSnapshot()), item.getCreatedAt(),
                item.getClientSignature(), item.getClientSignedAt(), item.getClientSignatureImage(),
                item.getCoordinatorSignature(), item.getCoordinatorSignedAt(), item.getCoordinatorSignatureImage(),
                canSign, canSign ? user.getSavedSigningName() : null, canSign ? user.getSavedSignatureImage() : null);
    }

    private static boolean isClosed(Inquiry inquiry) {
        Event event = inquiry.getEvent();
        return event != null && (event.getStatus() == EventStatus.CANCELLED || event.getStatus() == EventStatus.CLOSED);
    }

    private static BusinessException error(String message) {
        return new BusinessException(message, "AGREEMENT_AMENDMENT_INVALID");
    }
}
