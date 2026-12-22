package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.*;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.payload.ConvertToEventRequest;
import com.aicc.eventmanagement.repositories.*;
import com.aicc.eventmanagement.util.CategoryUtils;
import com.aicc.eventmanagement.util.VenueBookingWindow;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Manages signatures, receipt review, and booking an inquiry after payment is verified. */
@Service
@RequiredArgsConstructor
@Transactional
public class BookingAgreementService {
    private static final int MAX_SIGNATURE_BYTES = 256 * 1024;

    private final InquiryRepository inquiries;
    private final BookingAgreementRepository agreements;
    private final UserRepository users;
    private final VenueService venues;
    private final InquiryService inquiryService;
    private final ObjectMapper json;
    private final NotificationService notifications;

    public record Terms(String proposalNumber, String client, String eventType, LocalDate eventDate,
                        LocalDate endDate, Integer attendees, Long venueId, String venue, String venueDetails,
                        LocalDate bookedFrom, LocalDate bookedThrough, int totalEtb,
                        List<String> services, String proposalTerms,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String eventName,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String tableSetup) {}
    public record View(String state, Terms terms, String revision, String clientSignature, Instant clientSignedAt,
                       String coordinatorSignature, Instant coordinatorSignedAt, Instant receiptUploadedAt,
                       String rejectionReason, Instant verifiedAt, boolean client, boolean canManage,
                       String availabilityWarning, boolean paymentHoldActive, String savedSigningName,
                       byte[] clientSignatureImage, byte[] coordinatorSignatureImage, byte[] savedSignatureImage,
                       String receiptSource) {
        @com.fasterxml.jackson.annotation.JsonProperty("paymentDueAt")
        public Instant paymentDueAt() {
            if (clientSignedAt == null || coordinatorSignedAt == null) return null;
            return (clientSignedAt.isAfter(coordinatorSignedAt) ? clientSignedAt : coordinatorSignedAt)
                    .plus(java.time.Duration.ofDays(7));
        }
    }
    public record Receipt(byte[] contents, String type) {}

    /** Returns the agreement state visible to a client or the assigned coordinator. */
    @Transactional(readOnly = true)
    public View view(Long id, String username) {
        Inquiry inquiry = inquiries.findById(id).orElseThrow(() -> new EntityNotFoundException("Inquiry", id));
        User user = authorized(inquiry, username);
        return view(inquiry, user, agreements.findById(id).orElse(null));
    }

    /** Snapshots accepted proposal terms once so both signatures refer to identical terms. */
    public void prepareForAcceptedProposal(Inquiry inquiry) {
        if (inquiry == null || inquiry.getStatus() != EventStatus.PROPOSAL_ACCEPTED || inquiry.getEvent() != null) return;
        if (agreements.existsById(inquiry.getId())) return;

        BookingAgreement agreement = new BookingAgreement();
        agreement.setInquiryId(inquiry.getId());
        agreement.setTermsSnapshot(encode(currentTerms(inquiry)));
        agreements.save(agreement);
        notifyClient(inquiry, "Your booking contract is ready",
                "Open inquiry #" + inquiry.getId() + " to review and sign the contract before uploading payment.");
    }

    /** Records a party's signature and starts the venue hold when both signatures exist. */
    public View sign(Long id, String username, String signature, String revision, boolean rememberName,
                     String image, boolean rememberImage) {
        Inquiry inquiry = lock(id);
        User user = authorized(inquiry, username);
        requireAccepted(inquiry);
        String name = signature == null ? "" : signature.strip();
        if (name.length() < 2 || name.length() > 120) throw error("Enter your full name to sign.");
        Terms terms = currentTerms(inquiry);
        if (terms.bookedFrom().isBefore(LocalDate.now())) throw error("The venue booking window has already started.");
        String snapshot = encode(terms);
        if (!Objects.equals(revision, revision(snapshot))) throw error("The terms changed. Refresh and review them before signing.");
        BookingAgreement agreement = agreements.findById(id).orElseGet(BookingAgreement::new);
        if (agreement.getInquiryId() == null) {
            agreement.setInquiryId(id);
            agreement.setTermsSnapshot(snapshot);
        }
        if (!snapshot.equals(agreement.getTermsSnapshot())) {
            throw error("The signed terms differ from the current proposal. Ask the coordinator to review the booking.");
        }
        boolean signedBefore = agreement.getClientSignedAt() != null && agreement.getCoordinatorSignedAt() != null;
        boolean client = user.getRole() == Role.CLIENT;
        boolean addedSignature = (client ? agreement.getClientSignedAt() : agreement.getCoordinatorSignedAt()) == null;
        if (addedSignature) {
            byte[] signatureImage = signaturePng(image);
            if (client) {
                agreement.setClientSignature(name);
                agreement.setClientSignatureImage(signatureImage);
                agreement.setClientSignedAt(Instant.now());
            } else {
                agreement.setCoordinatorSignature(name);
                agreement.setCoordinatorSignatureImage(signatureImage);
                agreement.setCoordinatorSignedBy(user.getId());
                agreement.setCoordinatorSignedAt(Instant.now());
            }
            if (rememberImage && signatureImage != null) user.setSavedSignatureImage(signatureImage);
        }
        agreements.save(agreement);
        if (addedSignature && user.getRole() == Role.CLIENT && inquiry.getCoordinator() != null) {
            notifications.notifyUser(inquiry.getCoordinator().getId(), AppNotification.Destination.COORDINATOR_INQUIRY,
                    id, "Client signed the booking contract", "The client signed the contract for "
                            + inquiry.getEventName() + ". Open the inquiry to review the next booking action.");
        } else if (addedSignature && agreement.getClientSignedAt() == null) {
            notifyClient(inquiry, "AICC signed your booking contract",
                    "The coordinator signed your contract. Review and sign it to begin the seven-day payment hold.");
        }
        if (!signedBefore && agreement.getClientSignedAt() != null && agreement.getCoordinatorSignedAt() != null) {
            Instant signedAt = agreement.getClientSignedAt().isAfter(agreement.getCoordinatorSignedAt())
                    ? agreement.getClientSignedAt() : agreement.getCoordinatorSignedAt();
            venues.holdForContract(id, terms.venueId(), terms.bookedFrom(), terms.bookedThrough(), signedAt.plus(java.time.Duration.ofDays(7)));
            notifyClient(inquiry, "Contract signed", "The venue is held for seven days. Upload your payment receipt and allow time for coordinator review before the deadline.");
        }
        if (addedSignature && rememberName) {
            user.setSavedSigningName(name);
        }
        return view(inquiry, user, agreement);
    }

    private byte[] signaturePng(String image) {
        if (image == null) return null;
        String invalid = "The signature image is invalid. Choose the image again before signing.";
        if (image.length() > ((MAX_SIGNATURE_BYTES + 2) / 3) * 4) throw error(invalid);
        try {
            byte[] bytes = Base64.getDecoder().decode(image);
            if (bytes.length > MAX_SIGNATURE_BYTES) throw error(invalid);
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw error(invalid);
                var reader = readers.next();
                try {
                    reader.setInput(input, true, true);
                    if (!"png".equalsIgnoreCase(reader.getFormatName())
                            || reader.getWidth(0) > 640 || reader.getHeight(0) > 240) throw error(invalid);
                    var output = new ByteArrayOutputStream();
                    ImageIO.write(reader.read(0), "png", output);
                    if (output.size() > MAX_SIGNATURE_BYTES) throw error(invalid);
                    return output.toByteArray();
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | IllegalArgumentException ex) {
            throw error(invalid);
        }
    }

    /** Banks and payment platforms a client can name as the receipt's issuer; matches the client form. */
    public static final java.util.Set<String> RECEIPT_SOURCES = java.util.Set.of(
            "Commercial Bank of Ethiopia (CBE)", "Awash Bank", "Dashen Bank", "Bank of Abyssinia",
            "Hibret Bank", "telebirr", "M-PESA", "Chapa", "Other");

    /** Stores a client receipt for coordinator review, allowing replacement after rejection. */
    public View upload(Long id, String username, byte[] contents) {
        return upload(id, username, contents, null);
    }

    /** Stores a client receipt and the platform that issued it; the source is optional for older clients. */
    public View upload(Long id, String username, byte[] contents, String receiptSource) {
        String source = receiptSource == null || receiptSource.isBlank() ? null : receiptSource.strip();
        if (source != null && !RECEIPT_SOURCES.contains(source)) {
            throw error("Select the bank or payment platform that issued the receipt.");
        }
        Inquiry inquiry = lock(id);
        User user = authorized(inquiry, username);
        if (user.getRole() != Role.CLIENT) throw new AccessDeniedException("Only the client may upload a receipt.");
        BookingAgreement agreement = signed(inquiry);
        if (agreement.getReceiptUploadedAt() != null && agreement.getRejectionReason() == null) {
            throw error("A receipt is already awaiting review.");
        }
        agreement.setReceiptType(fileType(contents));
        agreement.setReceiptSource(source);
        agreement.setReceipt(contents);
        agreement.setReceiptUploadedAt(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        agreement.setRejectionReason(null);
        if (inquiry.getCoordinator() != null) {
            notifications.notifyUser(inquiry.getCoordinator().getId(),
                    AppNotification.Destination.COORDINATOR_INQUIRY, id, "Payment receipt ready to review",
                    "Review the receipt for inquiry #" + id + " before booking the venue.");
        }
        return view(inquiry, user, agreement);
    }

    /** Retrieves the stored receipt only after verifying inquiry access. */
    @Transactional(readOnly = true)
    public Receipt receipt(Long id, String username) {
        Inquiry inquiry = inquiries.findById(id).orElseThrow(() -> new EntityNotFoundException("Inquiry", id));
        authorized(inquiry, username);
        BookingAgreement agreement = agreements.findById(id).orElseThrow(() -> new EntityNotFoundException("Receipt", id));
        if (agreement.getReceipt() == null) throw new EntityNotFoundException("Receipt", id);
        return new Receipt(agreement.getReceipt(), agreement.getReceiptType());
    }

    /** Rejects the current receipt version and requests a corrected upload from the client. */
    public View reject(Long id, String username, String reason, String expectedReceipt) {
        Inquiry inquiry = lock(id);
        User user = requireCoordinator(inquiry, username);
        BookingAgreement agreement = signed(inquiry);
        requireCurrentReceipt(agreement, expectedReceipt);
        if (reason == null || reason.isBlank() || reason.length() > 1000) {
            throw error("Give the client a reason of up to 1,000 characters.");
        }
        agreement.setRejectionReason(reason.strip());
        notifyClient(inquiry, "Payment receipt needs replacement", "Open the inquiry to see the coordinator's feedback and upload a replacement.");
        return view(inquiry, user, agreement);
    }

    /** Locks the venue, verifies the current receipt, then converts the signed inquiry to an event. */
    public Event verifyAndBook(Long id, String username, String expectedReceipt) {
        Inquiry inquiry = lock(id);
        User coordinator = requireCoordinator(inquiry, username);
        BookingAgreement existing = agreements.findById(id)
                .orElseThrow(() -> error("Both parties must sign the contract first."));
        Terms signedTerms = decode(existing.getTermsSnapshot());
        venues.getByIdForUpdate(signedTerms.venueId());
        BookingAgreement agreement = signed(inquiry);
        requireCurrentReceipt(agreement, expectedReceipt);
        Terms terms = signedTerms;
        if (terms.bookedFrom().isBefore(LocalDate.now())) throw error("The venue booking window has already started.");
        ConvertToEventRequest request = new ConvertToEventRequest();
        request.setVenueId(terms.venueId());
        request.setVenue(terms.venue());
        request.setVenueDetails(terms.venueDetails());
        request.setCategories(terms.services());
        Event event = inquiryService.convertToEvent(id, request);
        agreement.setVerifiedBy(coordinator.getId());
        agreement.setVerifiedAt(Instant.now());
        notifyClient(inquiry, "Payment verified and venue booked",
                "The venue is reserved. Open your inquiry to follow event preparation.");
        return event;
    }

    private void notifyClient(Inquiry inquiry, String title, String message) {
        notifications.notifyUser(inquiry.getClientId(), AppNotification.Destination.CLIENT_INQUIRY,
                inquiry.getId(), title, message);
    }

    private View view(Inquiry inquiry, User user, BookingAgreement agreement) {
        boolean client = user.getRole() == Role.CLIENT;
        if (agreement == null && inquiry.getStatus() != EventStatus.PROPOSAL_ACCEPTED) {
            return new View("NOT_AVAILABLE", null, null, null, null, null, null, null, null, null, client, !client,
                    null, false, null, null, null, null, null);
        }
        Terms terms;
        if (agreement == null) {
            try { terms = currentTerms(inquiry); }
            catch (BusinessException e) {
                // Legacy/imported records may be accepted without a usable proposal.
                // Reading status must remain possible; signing still validates currentTerms.
                return new View("PROPOSAL_INCOMPLETE", null, null, null, null, null, null,
                        null, null, null, client, !client, null, false, null, null, null, null, null);
            }
        } else terms = decode(agreement.getTermsSnapshot());
        String revision = revision(agreement == null ? encode(terms) : agreement.getTermsSnapshot());
        if (agreement == null) {
            return new View("AWAITING_SIGNATURES", terms, revision, null, null, null, null, null, null, null, client, !client,
                    availabilityWarning(terms), false, user.getSavedSigningName(), null, null, user.getSavedSignatureImage(), null);
        }
        String state = agreement.getVerifiedAt() != null ? "BOOKED"
                : !matchesCurrentTerms(inquiry, agreement) ? "TERMS_CHANGED"
                : agreement.getRejectionReason() != null ? "RECEIPT_REJECTED"
                : agreement.getReceiptUploadedAt() != null ? "AWAITING_REVIEW"
                : agreement.getClientSignedAt() != null && agreement.getCoordinatorSignedAt() != null
                    ? "AWAITING_RECEIPT" : "AWAITING_SIGNATURES";
        boolean activeHold = !state.equals("BOOKED")
                && venues.hasContractHold(inquiry.getId(), terms.venueId(), terms.bookedFrom(), terms.bookedThrough());
        boolean canSign = state.equals("AWAITING_SIGNATURES")
                && (client ? agreement.getClientSignedAt() : agreement.getCoordinatorSignedAt()) == null;
        return new View(state, terms, revision, agreement.getClientSignature(), agreement.getClientSignedAt(),
                agreement.getCoordinatorSignature(), agreement.getCoordinatorSignedAt(), agreement.getReceiptUploadedAt(),
                agreement.getRejectionReason(), agreement.getVerifiedAt(), client, !client,
                state.equals("BOOKED") || state.equals("TERMS_CHANGED") || activeHold
                        ? null : availabilityWarning(terms), activeHold, canSign ? user.getSavedSigningName() : null,
                agreement.getClientSignatureImage(), agreement.getCoordinatorSignatureImage(),
                canSign ? user.getSavedSignatureImage() : null, agreement.getReceiptSource());
    }

    private boolean matchesCurrentTerms(Inquiry inquiry, BookingAgreement agreement) {
        if (inquiry.getStatus() != EventStatus.PROPOSAL_ACCEPTED || inquiry.getEvent() != null) return false;
        try {
            return encode(currentTerms(inquiry)).equals(agreement.getTermsSnapshot());
        } catch (BusinessException | EntityNotFoundException e) {
            return false;
        }
    }

    private String availabilityWarning(Terms terms) {
        if (terms.bookedFrom().isBefore(LocalDate.now())) return "The venue booking window has already started.";
        return venues.explainSingleVenueFit(terms.venueId(), terms.eventDate(), terms.endDate(),
                        terms.attendees(), terms.eventType(), terms.tableSetup())
                .filter(fit -> !fit.eligible()).map(fit -> String.join(" ", fit.blockers())).orElse(null);
    }

    private BookingAgreement signed(Inquiry inquiry) {
        requireAccepted(inquiry);
        BookingAgreement agreement = agreements.findById(inquiry.getId())
                .orElseThrow(() -> error("Both parties must sign the contract first."));
        if (agreement.getClientSignedAt() == null || agreement.getCoordinatorSignedAt() == null) {
            throw error("Both parties must sign the contract first.");
        }
        if (!encode(currentTerms(inquiry)).equals(agreement.getTermsSnapshot())) {
            throw error("The signed terms differ from the current proposal.");
        }
        return agreement;
    }

    private Terms currentTerms(Inquiry inquiry) {
        try {
            var proposal = json.readTree(inquiry.getProposal());
            var venueId = proposal.path("venueId");
            var price = proposal.path("price");
            if (!venueId.isIntegralNumber() || !price.isIntegralNumber() || !price.canConvertToInt() || price.asInt() <= 0) {
                throw error("The accepted proposal must include a venue and a positive total in ETB.");
            }
            Venue venue = venues.getById(venueId.asLong());
            LayoutCapacity.requireFit(venue, inquiry.getTableSetup(), inquiry.getExpectedAttendees());
            LocalDate start = inquiry.getEventDate();
            LocalDate end = inquiry.getEndDate() == null ? start : inquiry.getEndDate();
            if (end.isBefore(start)) throw error("The event end date cannot precede the start date.");
            var window = VenueBookingWindow.forEvent(inquiry.getEventType(), start, end,
                    venue.getSetupBufferDays(), venue.getTeardownBufferDays());
            var services = CategoryUtils.split(inquiry.getCategories());
            // An intentional empty proposal must not add services back into the contract.
            if (services.isEmpty() && !"[]".equals(inquiry.getCategories())) {
                services = CategoryUtils.split(inquiry.getRequestedCategories());
                if (services.isEmpty() && !"[]".equals(inquiry.getRequestedCategories())) {
                    services = CategoryUtils.categoriesForEventType(inquiry.getEventType());
                }
            }
            return new Terms(proposal.path("proposalNumber").asText(), inquiry.getClientName(), inquiry.getEventType(),
                    start, end, inquiry.getExpectedAttendees(), venue.getId(), proposal.path("venue").asText(venue.getName()),
                    proposal.path("venueDetails").asText(null), window.from(), window.through(), price.asInt(),
                    services, proposal.path("terms").asText(""), inquiry.getEventName(), inquiry.getTableSetup());
        } catch (IOException | IllegalArgumentException e) {
            throw error("The accepted proposal has no readable contract terms.");
        }
    }

    private static void requireCurrentReceipt(BookingAgreement agreement, String expectedReceipt) {
        if (agreement.getReceiptUploadedAt() == null || agreement.getRejectionReason() != null) {
            throw error("There is no receipt awaiting review.");
        }
        if (!agreement.getReceiptUploadedAt().toString().equals(expectedReceipt)) {
            throw error("The receipt changed. Download and review the current receipt.");
        }
    }

    private Inquiry lock(Long id) {
        return inquiries.findForCoordinatorUpdate(id).orElseThrow(() -> new EntityNotFoundException("Inquiry", id));
    }

    private User requireCoordinator(Inquiry inquiry, String username) {
        User user = authorized(inquiry, username);
        if (user.getRole() != Role.COORDINATOR) throw new AccessDeniedException("Only the assigned coordinator may review payment.");
        return user;
    }

    private User authorized(Inquiry inquiry, String username) {
        User user = users.findByUsername(username).orElseThrow(() -> new AccessDeniedException("Account unavailable."));
        if (user.getRole() == Role.CLIENT && user.getId().equals(inquiry.getClientId())) return user;
        if (user.getRole() == Role.COORDINATOR && inquiry.getCoordinator() != null
                && user.getId().equals(inquiry.getCoordinator().getId())) return user;
        throw new AccessDeniedException("Only the client and the assigned coordinator can access this contract.");
    }

    private static void requireAccepted(Inquiry inquiry) {
        if (inquiry.getStatus() != EventStatus.PROPOSAL_ACCEPTED || inquiry.getEvent() != null) {
            throw error("An accepted proposal without a booking is required.");
        }
    }

    private String encode(Terms terms) {
        try { return json.writeValueAsString(terms); }
        catch (IOException e) { throw new IllegalStateException("Could not save contract terms", e); }
    }

    private Terms decode(String snapshot) {
        try { return json.readValue(snapshot, Terms.class); }
        catch (IOException e) { throw new IllegalStateException("Could not read saved contract terms", e); }
    }

    private static String revision(String snapshot) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(snapshot.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static String fileType(byte[] bytes) {
        if (bytes != null && bytes.length >= 8 && bytes.length <= 5 * 1024 * 1024) {
            if (bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-') return "application/pdf";
            if ((bytes[0] & 255) == 137 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
                    && bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10) return "image/png";
            if ((bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255) return "image/jpeg";
        }
        throw error("Upload a PDF, PNG, or JPEG receipt up to 5 MB.");
    }

    private static BusinessException error(String message) {
        return new BusinessException(message, "BOOKING_AGREEMENT_REQUIRED");
    }
}
