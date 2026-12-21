package com.aicc.eventmanagement.integration;

import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.entities.Venue;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.payload.CreateInquiryRequest;
import com.aicc.eventmanagement.payload.SendProposalRequest;
import com.aicc.eventmanagement.repositories.VenueRepository;
import com.aicc.eventmanagement.services.InquiryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("Inquiry Flow Integration Tests")
class InquiryFlowIntegrationTest {

    @Autowired
    private InquiryService inquiryService;

    @Autowired
    private VenueRepository venues;

    @Autowired private com.aicc.eventmanagement.repositories.VendorRepository vendors;
    @Autowired private com.aicc.eventmanagement.repositories.InquiryRepository inquiries;
    @Autowired private com.aicc.eventmanagement.repositories.VenueBookingRepository bookings;
    @Autowired private com.aicc.eventmanagement.repositories.VendorAssignmentRepository offers;
    @Autowired private jakarta.persistence.EntityManager entityManager;

    private Venue venue;

    private CreateInquiryRequest createRequest;

    @BeforeEach
    void setUp() {
        venue = venues.save(Venue.builder().name("Integration Hall").capacity(300).active(true).build());
        createRequest = CreateInquiryRequest.builder()
                .clientId(1L)
                .clientName("Integration Test Client")
                .eventType("conference")
                .eventDate(LocalDate.now().plusDays(30))
                .expectedAttendees(200)
                .requirements("Projector, catering")
                .build();
    }

    @Test
    void rejectsAttendanceBeyondActiveVenueCapacityBeforeSaving() {
        venue.setLayoutCapacities("{\"THEATRE\":250}");
        venues.save(venue);
        venues.save(Venue.builder().name("Inactive large venue").capacity(8000).active(false).build());
        createRequest.setTableSetup("THEATRE");
        long initialInquiries = inquiries.count();

        for (int attendees : List.of(7000, 251)) {
            createRequest.setExpectedAttendees(attendees);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> inquiryService.createInquiry(createRequest))
                    .isInstanceOf(com.aicc.eventmanagement.exceptions.BusinessException.class)
                    .hasMessageContaining("The limit is 250");
        }
        assertThat(inquiries.count()).isEqualTo(initialInquiries);

        createRequest.setExpectedAttendees(250);
        assertThat(inquiryService.createInquiry(createRequest).getId()).isNotNull();
    }

    @Test
    void preferencesPersistTogetherWithoutBookingAndCanBeCleared() {
        var studio = vendors.save(com.aicc.eventmanagement.entities.Vendor.builder()
                .companyName("Forum sound").serviceCategory("av").build());
        createRequest.setPreferredVenueId(venue.getId());
        createRequest.setTableSetup("CABARET");
        createRequest.setRequestedGuestsPerTable(6);
        createRequest.setRequestedCategories(List.of("av"));
        createRequest.setPreferredVendorIds(List.of(studio.getId()));
        long initialBookings = bookings.count();
        long initialOffers = offers.count();
        Long id = inquiryService.createInquiry(createRequest).getId();
        entityManager.flush();
        entityManager.clear();
        var received = com.aicc.eventmanagement.payload.InquiryResponse.from(inquiryService.getInquiryById(id));
        assertThat(received.getPreferredVenueName()).isEqualTo("Integration Hall");
        assertThat(received.getRequestedTableLayout()).isEqualTo("CABARET");
        assertThat(received.getRequestedGuestsPerTable()).isEqualTo(6);
        assertThat(received.getPreferredVendorIds()).containsExactly(studio.getId());
        assertThat(received.getPreferredVendorNames()).containsEntry(studio.getId(), "Forum sound");
        assertThat(bookings.count()).isEqualTo(initialBookings);
        assertThat(offers.count()).isEqualTo(initialOffers);
        var cleared = inquiryService.updatePreferences(id, null, List.of());
        assertThat(cleared.getPreferredVenueId()).isNull();
        assertThat(cleared.getPreferredVendorIds()).isNull();
    }

    @Test
    void rejectsRoundTablePreferencesForClassroomSeating() {
        createRequest.setTableSetup("CLASSROOM");
        createRequest.setRequestedGuestsPerTable(8);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> inquiryService.createInquiry(createRequest))
                .hasMessageContaining("table size");
    }

    @Test
    void rejectsPreferenceForAnUnrequestedService() {
        var studio = vendors.save(com.aicc.eventmanagement.entities.Vendor.builder()
                .companyName("Forum photographer").serviceCategory("photography").build());
        createRequest.setRequestedCategories(List.of("security"));
        createRequest.setPreferredVendorIds(List.of(studio.getId()));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> inquiryService.createInquiry(createRequest))
                .hasMessageContaining("external services");
    }

    @Test
    @DisplayName("Full flow: create inquiry → send proposal → accept proposal")
    void testFullInquiryToProposalFlow() {
        // 1. Create inquiry
        Inquiry created = inquiryService.createInquiry(createRequest);

        assertThat(created.getStatus()).isEqualTo(EventStatus.INQUIRY_SUBMITTED);
        assertThat(created.getId()).isNotNull();

        // 2. Send proposal (as coordinator)
        SendProposalRequest proposalRequest = SendProposalRequest.builder()
                .venue(venue.getName())
                .venueId(venue.getId())
                .price(150000)
                .terms("50% deposit required. Full payment 2 weeks before event.")
                .pricingTier("standard")
                .build();

        Inquiry withProposal = inquiryService.sendProposal(
                created.getId(), proposalRequest, Role.COORDINATOR);

        assertThat(withProposal.getStatus()).isEqualTo(EventStatus.PROPOSAL_SENT);
        assertThat(withProposal.getProposal()).isNotNull();

        // 3. Accept proposal (as client)
        Inquiry accepted = inquiryService.acceptProposal(
                withProposal.getId(), Role.CLIENT);

        assertThat(accepted.getStatus()).isEqualTo(EventStatus.PROPOSAL_ACCEPTED);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> inquiryService.updatePreferences(accepted.getId(), null, List.of()))
                .hasMessageContaining("proposal decision");
    }

    @Test
    @DisplayName("Requesting changes keeps the proposal pending; rejection is terminal")
    void testChangeRequestAndTerminalRejection() {
        // 1. Create inquiry and send proposal
        Inquiry created = inquiryService.createInquiry(createRequest);

        SendProposalRequest proposalRequest = SendProposalRequest.builder()
                .venue(venue.getName())
                .venueId(venue.getId())
                .price(150000)
                .terms("50% deposit required")
                .build();

        Inquiry withProposal = inquiryService.sendProposal(
                created.getId(), proposalRequest, Role.COORDINATOR);

        // 2. Client requests changes
        Inquiry changeRequested = inquiryService.requestProposalChanges(
                withProposal.getId(),
                "Please revise the price",
                Role.CLIENT
        );

        assertThat(changeRequested.getStatus()).isEqualTo(EventStatus.PROPOSAL_SENT);
        assertThat(changeRequested.getRequirements()).contains("Please revise the price");

        // 3. Client rejects the proposal
        Inquiry rejected = inquiryService.rejectProposal(
                withProposal.getId(),
                Role.CLIENT
        );

        assertThat(rejected.getStatus()).isEqualTo(EventStatus.PROPOSAL_REJECTED);
    }

    @Test
    @DisplayName("Should parse proposal JSON correctly")
    void testProposalJsonStructure() {
        Inquiry created = inquiryService.createInquiry(createRequest);

        SendProposalRequest proposalRequest = SendProposalRequest.builder()
                .venue("Ballroom B")
                .venueId(venue.getId())
                .price(200000)
                .terms("Full payment required")
                .pricingTier("premium")
                .build();

        Inquiry withProposal = inquiryService.sendProposal(
                created.getId(), proposalRequest, Role.COORDINATOR);

        // Verify JSON was stored
        String proposalJson = withProposal.getProposal();

        assertThat(proposalJson).isNotNull();
        assertThat(proposalJson).contains("Ballroom B");
        assertThat(proposalJson).contains("200000");
        assertThat(proposalJson).contains("premium");
    }

    @Test
    @DisplayName("External event requirements use selected categories and omit in-house catering")
    void eventUsesClientChosenCategories() {
        CreateInquiryRequest inquiry = CreateInquiryRequest.builder()
                .clientId(1L)
                .clientName("Category Test Client")
                .eventType("conference")
                .eventDate(LocalDate.now().plusDays(60))
                .expectedAttendees(100)
                .requestedCategories(List.of("av", "catering"))
                .build();

        Inquiry created = inquiryService.createInquiry(inquiry);

        SendProposalRequest proposal = SendProposalRequest.builder()
                .venue(venue.getName())
                .venueId(venue.getId())
                .price(100000)
                .terms("Standard")
                .categories(List.of("av", "catering"))
                .build();

        inquiryService.sendProposal(
                created.getId(), proposal, Role.COORDINATOR);

        inquiryService.acceptProposal(
                created.getId(), null, Role.CLIENT);

        var convert = new com.aicc.eventmanagement.payload.ConvertToEventRequest();
        convert.setName("Category Test Event");

        var event = inquiryService.convertToEvent(created.getId(), convert);

        assertThat(com.aicc.eventmanagement.util.CategoryUtils.split(
                event.getRequiredCategories()))
                .containsExactly("av");

        assertThat(com.aicc.eventmanagement.util.CategoryUtils.split(
                event.getRequiredCategories()))
                .doesNotContain("security", "catering");

        assertThat(com.aicc.eventmanagement.util.CategoryUtils.split(
                event.getInquiry().getCategories()))
                .containsExactlyInAnyOrder("av", "catering");
    }

    @Test
    @DisplayName("Client can edit categories at accept time")
    void clientEditsAtAccept() {
        CreateInquiryRequest inquiry = CreateInquiryRequest.builder()
                .clientId(1L)
                .clientName("Category Edit Client")
                .eventType("conference")
                .eventDate(LocalDate.now().plusDays(50))
                .expectedAttendees(80)
                .requestedCategories(List.of("av", "catering", "security"))
                .build();

        Inquiry created = inquiryService.createInquiry(inquiry);

        SendProposalRequest proposal = SendProposalRequest.builder()
                .venue(venue.getName())
                .venueId(venue.getId())
                .price(90000)
                .terms("Standard")
                .categories(List.of("av", "catering", "security"))
                .build();

        inquiryService.sendProposal(
                created.getId(), proposal, Role.COORDINATOR);

        inquiryService.acceptProposal(
                created.getId(), List.of("av", "catering"), Role.CLIENT);

        Inquiry after = inquiryService.getInquiryById(created.getId());

        assertThat(com.aicc.eventmanagement.util.CategoryUtils.split(
                after.getCategories()))
                .containsExactlyInAnyOrder("av", "catering");
    }
}
