package com.aicc.eventmanagement.integration;

import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.Venue;
import com.aicc.eventmanagement.entities.VenueBooking;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.repositories.BookingAgreementRepository;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.InquiryRepository;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VenueBookingRepository;
import com.aicc.eventmanagement.repositories.VenueRepository;
import com.aicc.eventmanagement.security.JwtUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies brochure layout capacities and venue availability checks across proposal,
 * contract hold, and final receipt-verified booking over the real HTTP endpoints.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:booking-availability-http;DB_CLOSE_DELAY=-1",
        "spring.jpa.open-in-view=false",
        "app.email.enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BookingAvailabilityIntegrationTest {

    @Autowired private MockMvc http;
    @Autowired private ObjectMapper json;
    @Autowired private JwtUtils jwt;
    @Autowired private UserRepository users;
    @Autowired private VenueRepository venues;
    @Autowired private InquiryRepository inquiries;
    @Autowired private EventRepository events;
    @Autowired private VenueBookingRepository bookings;
    @Autowired private BookingAgreementRepository agreements;

    private String run;
    private User client;
    private User coordinator;
    private User admin;
    private Venue room03;
    private Venue room05;

    @BeforeEach
    void setup() {
        run = UUID.randomUUID().toString().substring(0, 8);
        client = user("ba-client", Role.CLIENT);
        coordinator = user("ba-coord", Role.COORDINATOR);
        admin = user("ba-admin", Role.ADMIN);
        room03 = venues.save(Venue.builder()
                .name("Meeting Room 03 " + run)
                .capacity(288)
                .layoutCapacities("{\"THEATRE\":288,\"CLASSROOM\":132,\"BANQUET\":250,\"CABARET\":175}")
                .setupBufferDays(1)
                .teardownBufferDays(1)
                .active(true)
                .build());
        room05 = venues.save(Venue.builder()
                .name("Meeting Room 05 " + run)
                .capacity(483)
                .layoutCapacities("{\"THEATRE\":483,\"CLASSROOM\":200,\"BANQUET\":360,\"CABARET\":252}")
                .setupBufferDays(1)
                .teardownBufferDays(1)
                .active(true)
                .build());
    }

    @Test
    void publicServiceCategoriesCanBeReusedByTheBrowser() throws Exception {
        http.perform(MockMvcRequestBuilders.get("/api/v1/vendors/service-categories"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, private"));
    }

    @Test
    void singleVenueCheckCountsOnlyConfirmedBookingsAndUnexpiredHolds() {
        LocalDate start = LocalDate.now().plusDays(60);
        LocalDateTime now = LocalDateTime.now().withNano(0);
        bookings.saveAll(List.of(
                VenueBooking.builder().venue(room03).bookingDate(start)
                        .status(VenueBooking.BookingStatus.HELD).expiresAt(now.plusHours(1)).build(),
                VenueBooking.builder().venue(room03).bookingDate(start.plusDays(1))
                        .status(VenueBooking.BookingStatus.HELD).expiresAt(now).build(),
                VenueBooking.builder().venue(room03).bookingDate(start.plusDays(2))
                        .status(VenueBooking.BookingStatus.CONFIRMED).build(),
                VenueBooking.builder().venue(room05).bookingDate(start)
                        .status(VenueBooking.BookingStatus.CONFIRMED).build()));

        assertThat(bookings.countBlockingRowsForVenueExcludingEvent(
                room03.getId(), start, start.plusDays(2), -1L, now)).isEqualTo(2);
    }

    @Test
    void bookingChecksLayoutCapacityFromBrochureBeforeReserving() throws Exception {
        LocalDate eventDate = LocalDate.now().plusDays(40);
        long classroomInquiry = createInquiry(eventDate, 200, "CLASSROOM");

        // 200 guests fit in Meeting Room 03 Theatre (288), not Classroom (132); Meeting Room 05 Classroom (200) fits.
        JsonNode options = call(POST, "/booking-options", coordinator,
                Map.of("date", eventDate.toString(), "attendees", 200, "eventType", "conference",
                        "tableSetup", "CLASSROOM", "flexibleDays", 0), 200).path("options");
        assertThat(nodes(options)).extracting(o -> o.path("venueId").asLong())
                .doesNotContain(room03.getId())
                .contains(room05.getId());

        JsonNode rejectedProposal = call(POST, "/inquiries/" + classroomInquiry + "/proposal", coordinator,
                Map.of("venue", room03.getName(), "venueId", room03.getId(), "price", 60000,
                        "terms", "Standard AICC terms", "categories", List.of("venue")), 400);
        assertThat(rejectedProposal.path("code").asText()).isEqualTo("LAYOUT_CAPACITY_EXCEEDED");

        // Sending for Meeting Room 05 (Classroom 200) succeeds and books setup + event + teardown.
        call(POST, "/inquiries/" + classroomInquiry + "/proposal", coordinator,
                Map.of("venue", room05.getName(), "venueId", room05.getId(), "price", 80000,
                        "terms", "Standard AICC terms", "categories", List.of("venue")), 200);
        call(PATCH, "/inquiries/" + classroomInquiry + "/accept", client, null, 200);
        String receiptAt = signBothAndUploadReceipt(classroomInquiry);
        JsonNode event = call(POST, "/inquiries/" + classroomInquiry + "/booking-agreement/receipt/verify",
                coordinator, Map.of("receiptUploadedAt", receiptAt), 200);
        assertThat(event.path("venueId").asLong()).isEqualTo(room05.getId());
        assertThat(bookings.findByVenueId(room05.getId()))
                .hasSize(3)
                .allSatisfy(row -> {
                    assertThat(row.getStatus()).isEqualTo(VenueBooking.BookingStatus.CONFIRMED);
                    assertThat(row.getHeldBy()).isNull();
                    assertThat(row.getExpiresAt()).isNull();
                });

        // Meanwhile, 200 guests in Meeting Room 03 Banquet (capacity 250) succeeds on booking.
        long banquetInquiry = createInquiry(eventDate.plusDays(10), 200, "BANQUET");
        call(POST, "/inquiries/" + banquetInquiry + "/proposal", coordinator,
                Map.of("venue", room03.getName(), "venueId", room03.getId(), "price", 70000,
                        "terms", "Banquet terms", "categories", List.of("venue")), 200);
        call(PATCH, "/inquiries/" + banquetInquiry + "/accept", client, null, 200);
        String banquetReceipt = signBothAndUploadReceipt(banquetInquiry);
        call(POST, "/inquiries/" + banquetInquiry + "/booking-agreement/receipt/verify",
                coordinator, Map.of("receiptUploadedAt", banquetReceipt), 200);
        assertThat(bookings.findByVenueId(room03.getId()))
                .extracting(VenueBooking::getBookingDate)
                .containsExactlyInAnyOrder(eventDate.plusDays(9), eventDate.plusDays(10), eventDate.plusDays(11));
    }

    @Test
    void oneDayBookingOnThe25thBlocksTheSameRoomOnThe26th() throws Exception {
        LocalDate firstDate = LocalDate.now().plusMonths(2).withDayOfMonth(25);
        long firstInquiry = createInquiry(firstDate, 100, "BANQUET");
        var firstProposal = Map.of("venue", room03.getName(), "venueId", room03.getId(), "price", 50000,
                "terms", "Standard AICC terms", "categories", List.of("venue"));
        call(POST, "/inquiries/" + firstInquiry + "/proposal", coordinator, firstProposal, 200);
        call(PATCH, "/inquiries/" + firstInquiry + "/accept", client, null, 200);
        String receiptAt = signBothAndUploadReceipt(firstInquiry);
        call(POST, "/inquiries/" + firstInquiry + "/booking-agreement/receipt/verify",
                coordinator, Map.of("receiptUploadedAt", receiptAt), 200);

        assertThat(bookings.findByVenueId(room03.getId()))
                .extracting(VenueBooking::getBookingDate)
                .containsExactlyInAnyOrder(firstDate.minusDays(1), firstDate, firstDate.plusDays(1));

        long secondInquiry = createInquiry(firstDate.plusDays(1), 100, "BANQUET");
        JsonNode blocked = call(POST, "/inquiries/" + secondInquiry + "/proposal", coordinator, firstProposal, 409);
        assertThat(blocked.path("code").asText()).isEqualTo("PROPOSAL_VENUE_UNAVAILABLE");
        call(POST, "/inquiries/" + secondInquiry + "/proposal", coordinator,
                Map.of("venue", room05.getName(), "venueId", room05.getId(), "price", 50000,
                        "terms", "Standard AICC terms", "categories", List.of("venue")), 200);
    }

    @Test
    void competingBufferOverlapAndBlackoutAreBlockedUntilHoldExpires() throws Exception {
        LocalDate firstDate = LocalDate.now().plusDays(70);
        // Second event starts 2 days after firstDate: its setup day (firstDate + 1) collides with first's teardown day.
        LocalDate overlappingDate = firstDate.plusDays(2);

        long firstInquiry = createInquiry(firstDate, 100, "BANQUET");
        call(POST, "/inquiries/" + firstInquiry + "/proposal", coordinator,
                Map.of("venue", room03.getName(), "venueId", room03.getId(), "price", 50000,
                        "terms", "First contract", "categories", List.of("venue")), 200);
        long secondInquiry = createInquiry(overlappingDate, 100, "BANQUET");
        call(POST, "/inquiries/" + secondInquiry + "/proposal", coordinator,
                Map.of("venue", room03.getName(), "venueId", room03.getId(), "price", 50000,
                        "terms", "Competing contract", "categories", List.of("venue")), 200);

        call(PATCH, "/inquiries/" + firstInquiry + "/accept", client, null, 200);
        signBoth(firstInquiry);
        call(PATCH, "/inquiries/" + secondInquiry + "/accept", client, null, 200);

        // Agreement view warns about the overlapping hold, and the second signature is rejected.
        JsonNode secondView = call(GET, "/inquiries/" + secondInquiry + "/booking-agreement", client, null, 200);
        assertThat(secondView.path("availabilityWarning").asText()).contains("hold");
        String secondRev = secondView.path("revision").asText();
        call(POST, "/inquiries/" + secondInquiry + "/booking-agreement/signature", client,
                Map.of("name", "Client", "revision", secondRev, "consent", true), 200);
        call(POST, "/inquiries/" + secondInquiry + "/booking-agreement/signature", coordinator,
                Map.of("name", "Coordinator", "revision", secondRev, "consent", true), 409);

        // Once the first inquiry's hold expires, the second inquiry can sign, upload, and book.
        List<VenueBooking> heldRows = bookings.findByVenueId(room03.getId());
        heldRows.forEach(row -> row.setExpiresAt(LocalDateTime.now().minusMinutes(5)));
        bookings.saveAllAndFlush(heldRows);

        call(POST, "/inquiries/" + secondInquiry + "/booking-agreement/signature", coordinator,
                Map.of("name", "Coordinator", "revision", secondRev, "consent", true), 200);

        // Adding an admin blackout on the second event's teardown day blocks final booking atomically.
        LocalDate teardownDay = overlappingDate.plusDays(1);
        JsonNode blackout = call(POST, "/venues/" + room03.getId() + "/unavailable-dates", admin,
                Map.of("date", teardownDay.toString(), "reason", "Maintenance"), 201);
        String receiptAt = uploadReceipt(secondInquiry);
        JsonNode blockedBooking = call(POST, "/inquiries/" + secondInquiry + "/booking-agreement/receipt/verify",
                coordinator, Map.of("receiptUploadedAt", receiptAt), 400);
        assertThat(blockedBooking.path("code").asText()).isEqualTo("VENUE_UNAVAILABLE");
        assertThat(events.findByInquiryId(secondInquiry)).isEmpty();
        assertThat(agreements.findById(secondInquiry).orElseThrow().getVerifiedAt()).isNull();

        // Removing the blackout allows final booking to succeed.
        call(HttpMethod.DELETE, "/venues/" + room03.getId() + "/unavailable-dates/" + blackout.path("id").asLong(),
                admin, null, 204);
        call(POST, "/inquiries/" + secondInquiry + "/booking-agreement/receipt/verify",
                coordinator, Map.of("receiptUploadedAt", receiptAt), 200);
        assertThat(events.findByInquiryId(secondInquiry)).isPresent();
    }

    private long createInquiry(LocalDate eventDate, int attendees, String tableSetup) throws Exception {
        return call(POST, "/inquiries", client, Map.of(
                "clientId", client.getId(),
                "clientName", client.getFullName(),
                "eventType", "conference",
                "eventDate", eventDate.toString(),
                "expectedAttendees", attendees,
                "tableSetup", tableSetup,
                "requestedCategories", List.of("venue")
        ), 201).path("id").asLong();
    }

    private void signBoth(long inquiryId) throws Exception {
        String revision = call(GET, "/inquiries/" + inquiryId + "/booking-agreement", client, null, 200).path("revision").asText();
        call(POST, "/inquiries/" + inquiryId + "/booking-agreement/signature", client,
                Map.of("name", "Client", "revision", revision, "consent", true), 200);
        call(POST, "/inquiries/" + inquiryId + "/booking-agreement/signature", coordinator,
                Map.of("name", "Coordinator", "revision", revision, "consent", true), 200);
    }

    private String signBothAndUploadReceipt(long inquiryId) throws Exception {
        signBoth(inquiryId);
        return uploadReceipt(inquiryId);
    }

    private String uploadReceipt(long inquiryId) throws Exception {
        var file = new MockMultipartFile("receipt", "receipt.pdf", "application/pdf",
                "%PDF-1.4 capstone receipt fixture".getBytes(StandardCharsets.UTF_8));
        var result = http.perform(MockMvcRequestBuilders.multipart("/api/v1/inquiries/" + inquiryId + "/booking-agreement/receipt")
                        .file(file)
                        .header("Authorization", "Bearer " + jwt.generateJwtToken(client.getUsername(), "CLIENT")))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).path("receiptUploadedAt").asText();
    }

    private JsonNode call(HttpMethod method, String path, User actor, Object body, int expectedStatus) throws Exception {
        var request = MockMvcRequestBuilders.request(method, "/api/v1" + path)
                .header("Authorization", "Bearer " + jwt.generateJwtToken(actor.getUsername(), actor.getRole().name()));
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        }
        var result = http.perform(request).andExpect(status().is(expectedStatus)).andReturn();
        byte[] bytes = result.getResponse().getContentAsByteArray();
        return bytes.length == 0 ? json.createObjectNode() : json.readTree(bytes);
    }

    private List<JsonNode> nodes(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).toList();
    }

    private User user(String prefix, Role role) {
        String suffix = run + "-" + UUID.randomUUID().toString().substring(0, 4);
        return users.save(User.builder()
                .username(prefix + "-" + suffix)
                .fullName(prefix + " " + suffix)
                .email(prefix + "-" + suffix + "@example.test")
                .passwordHash("not-used-jwt-test")
                .role(role)
                .isActive(true)
                .build());
    }
}
