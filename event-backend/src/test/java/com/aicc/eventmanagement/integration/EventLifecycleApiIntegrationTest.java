package com.aicc.eventmanagement.integration;

import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.entities.Venue;
import com.aicc.eventmanagement.entities.VenueBooking;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.repositories.ChecklistRepository;
import com.aicc.eventmanagement.repositories.BookingAgreementRepository;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.InquiryRepository;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real controllers, JWT authorization, services and persistence. Deliberately has
 * no test-wide transaction: every HTTP action must commit and serialize on its own.
 * Reference users/venues/vendors are fixtures; all lifecycle operations use the API.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:lifecycle-http;DB_CLOSE_DELAY=-1",
        "spring.jpa.open-in-view=false",
        "app.email.enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EventLifecycleApiIntegrationTest {
    @Autowired private MockMvc http;
    @Autowired private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    @Test
    void onlyAdminCanProvisionCoordinatorAccounts() throws Exception {
        User admin = user("admin", Role.ADMIN);
        String path = "/admin/coordinators";
        String username = "staff-" + run;
        String password = "Fixture-only-password";
        var payload = Map.of("fullName", "Demo Coordinator", "username", username,
                "email", username + "@example.test", "password", password);
        call(GET, path, coordinator, null, 403);
        call(POST, path, coordinator, payload, 403);
        JsonNode created = call(POST, path, admin, payload, 201);
        assertThat(created.path("username").asText()).isEqualTo(username);
        assertThat(created.has("passwordHash")).isFalse();
        assertThat(created.has("password")).isFalse();
        User account = users.findByUsername(username).orElseThrow();
        assertThat(account.getRole()).isEqualTo(Role.COORDINATOR);
        assertThat(passwordEncoder.matches(password, account.getPasswordHash())).isTrue();
        assertThat(nodes(call(GET, path, admin, null, 200)))
                .anySatisfy(item -> assertThat(item.path("username").asText()).isEqualTo(username));
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000).times(1))
                .sendWorkflowNotification(org.mockito.ArgumentMatchers.argThat(notice ->
                        (username + "@example.test").equals(notice.recipient())
                                && "Your AICC coordinator account is ready".equals(notice.title())
                                && notice.path() != null && notice.path().startsWith("/reset-password#token=")));
        call(POST, path, admin, payload, 409);
    }
    @Autowired private com.aicc.eventmanagement.services.InquiryService inquiryService;

    @Autowired private ObjectMapper json;
    @Autowired private com.aicc.eventmanagement.repositories.TransitionHistoryRepository managementHistory;
    @Autowired private com.aicc.eventmanagement.services.ChecklistService assistanceChecklists;
    @Autowired private com.aicc.eventmanagement.services.AutomaticAssistance assistance;
    @Autowired private org.springframework.transaction.PlatformTransactionManager assistanceTransactions;

    @Autowired private com.aicc.eventmanagement.services.BookingFollowupService followups;
    @Autowired private com.aicc.eventmanagement.services.AvailabilityWatchService availabilityWatches;
    @Autowired private com.aicc.eventmanagement.repositories.AvailabilityWatchRepository watchRecords;
    @Autowired private com.aicc.eventmanagement.repositories.PasswordRecoveryRepository recoveryRecords;
    @Autowired private com.aicc.eventmanagement.services.NotificationService notifications;
    @Autowired private com.aicc.eventmanagement.repositories.BookingFollowupRepository followupStates;
    @Autowired private com.aicc.eventmanagement.services.VendorService vendorService;
    @Autowired private com.aicc.eventmanagement.services.WorkflowScheduler workflowScheduler;
    @org.springframework.boot.test.mock.mockito.SpyBean
    private com.aicc.eventmanagement.services.EmailService workflowEmail;

    @org.springframework.boot.test.mock.mockito.MockBean
    private com.aicc.eventmanagement.services.FaydaSandboxService faydaSandbox;
    @Autowired private JwtUtils jwt;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private VendorRepository vendors;
    @Autowired private VenueRepository venues;
    @Autowired private EventRepository events;
    @Autowired private InquiryRepository inquiries;
    @Autowired private BookingAgreementRepository agreements;
    @Autowired private ChecklistRepository tasks;
    @Autowired private VendorAssignmentRepository assignments;
    @Autowired private VenueBookingRepository bookings;

    private String run;
    private LocalDate date;
    private User client;
    private User coordinator;
    private Venue venue;

    @BeforeEach
    void referenceData() throws Exception {
        try (var connection = jdbc.getDataSource().getConnection()) {
            String url = connection.getMetaData().getURL();
            assertThat(url.startsWith("jdbc:h2:mem:lifecycle-http")
                    || url.matches("jdbc:mysql://(?:localhost|127\\.0\\.0\\.1):3306/aicc_validation_[a-f0-9]{8}")).isTrue();
        }
        // Prior scenarios stay available for audit assertions but cannot alter this ranking.
        jdbc.update("UPDATE vendors SET is_active = false");
        run = UUID.randomUUID().toString().substring(0, 8);
        date = LocalDate.now().plusDays(90);
        client = user("client", Role.CLIENT);
        coordinator = user("coordinator", Role.COORDINATOR);
        venue = venues.save(Venue.builder().name("Lifecycle Hall " + run).capacity(300)
                .setupBufferDays(1).teardownBufferDays(1).active(true).build());
    }





    @Autowired private jakarta.persistence.EntityManagerFactory entityManagers;

    @Test
    void requestsWithMissingOrInvalidValuesReturn400WithTheNameOfTheValue() throws Exception {
        JsonNode missing = call(GET, "/venues/available", coordinator, null, 400);
        assertThat(missing.path("code").asText()).isEqualTo("MISSING_VALUE");
        assertThat(missing.path("message").asText()).contains("date");
        JsonNode invalid = call(GET, "/venues/available?date=not-a-date", coordinator, null, 400);
        assertThat(invalid.path("code").asText()).isEqualTo("INVALID_VALUE");
        assertThat(invalid.path("message").asText()).contains("date").doesNotContain("LocalDate");
        assertThat(call(POST, "/inquiries", client, null, 400).path("code").asText()).isEqualTo("INVALID_REQUEST");
    }

    @Test
    void eventAndInquiryListsDoNotRunOneQueryPerRow() throws Exception {
        var statistics = entityManagers.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            bookedEventRows(2);
            long eventsBefore = queriesFor(statistics, "/events");
            long inquiriesBefore = queriesFor(statistics, "/inquiries");
            long clientBefore = queriesFor(statistics, "/inquiries/client/" + client.getId());
            bookedEventRows(20);
            assertThat(queriesFor(statistics, "/events")).isLessThanOrEqualTo(eventsBefore + 3);
            assertThat(queriesFor(statistics, "/inquiries")).isLessThanOrEqualTo(inquiriesBefore + 3);
            assertThat(queriesFor(statistics, "/inquiries/client/" + client.getId())).isLessThanOrEqualTo(clientBefore + 3);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @Test
    void staffCanListOpenVendorOffers() throws Exception {
        bookedEventRows(1);
        var event = events.findByInquiry_ClientId(client.getId()).get(0);
        var offer = assignments.save(com.aicc.eventmanagement.entities.VendorAssignment.builder()
                .event(event).serviceCategory("av")
                .status(com.aicc.eventmanagement.enums.VendorAssignmentStatus.OPEN).build());
        assertThat(nodes(call(GET, "/assignments/open", coordinator, null, 200)))
                .anySatisfy(item -> assertThat(item.path("id").asLong()).isEqualTo(offer.getId()));
    }

    private long queriesFor(org.hibernate.stat.Statistics statistics, String path) throws Exception {
        statistics.clear();
        call(GET, path, path.contains("/client/") ? client : coordinator, null, 200);
        return statistics.getPrepareStatementCount();
    }

    private void bookedEventRows(int count) {
        for (int row = 0; row < count; row++) {
            var inquiry = inquiries.save(com.aicc.eventmanagement.entities.Inquiry.builder()
                    .clientId(client.getId()).clientName(client.getFullName()).coordinator(coordinator)
                    .eventType("conference").eventDate(date).expectedAttendees(50)
                    .status(EventStatus.EVENT_CREATED).build());
            var event = events.save(com.aicc.eventmanagement.entities.Event.builder()
                    .inquiry(inquiry).name("List row " + row).status(EventStatus.CANCELLED).build());
            tasks.save(com.aicc.eventmanagement.entities.Checklist.builder()
                    .event(event).itemName("Task").isComplete(false).build());
        }
    }

    @Test
    void inquiryStoresTableSetupAndAcceptsTheNewServiceCategories() throws Exception {
        Map<String, Object> request = new java.util.HashMap<>();
        request.put("clientId", client.getId()); request.put("clientName", client.getFullName());
        request.put("eventType", "meeting"); request.put("eventDate", date.toString());
        request.put("expectedAttendees", 100); request.put("tableSetup", "BANQUET");
        request.put("requestedCategories", List.of("tv", "screen", "booth builder"));
        JsonNode created = call(POST, "/inquiries", client, request, 201);
        JsonNode stored = call(GET, "/inquiries/" + created.path("id").asLong(), coordinator, null, 200);
        assertThat(stored.path("tableSetup").asText()).isEqualTo("BANQUET");
        assertThat(stored.path("requestedCategories").toString()).contains("tv", "screen", "booth_builder");
        request.put("tableSetup", "unsupported");
        call(POST, "/inquiries", client, request, 400);
    }

    @Test
    void revisedSignedProposalPreservesHistoryAndRequiresNewAcceptance() throws Exception {
        venue.setLayoutCapacities("{\"THEATRE\":300,\"CLASSROOM\":132}");venues.saveAndFlush(venue);
        long inquiry=acceptedInquiry();
        String originalRevision=call(GET,agreementPath(inquiry),client,null,200).path("revision").asText();
        signAndUpload(inquiry);
        assertThat(nodes(call(GET,"/venues/available?date="+date+"&endDate="+date.plusDays(1)+"&attendees=150&tableSetup=THEATRE&inquiryId="+inquiry,coordinator,null,200)))
                .anyMatch(row->row.path("id").asLong()==venue.getId());
        Map<String,Object> revision=new java.util.HashMap<>(proposal());
        revision.put("price",140000);revision.put("expectedVersion",1);
        revision.put("eventName","Annual Health Conference");revision.put("expectedAttendees",120);
        revision.put("tableSetup","CLASSROOM");revision.put("eventDate",date.plusDays(30).toString());
        revision.put("endDate",date.plusDays(30).toString());
        JsonNode unconfirmed = call(PUT,"/inquiries/"+inquiry+"/proposal",coordinator,revision,400);
        assertThat(unconfirmed.path("code").asText()).isEqualTo("AGREEMENT_RESET_CONFIRMATION_REQUIRED");
        JsonNode unchanged = call(GET,agreementPath(inquiry),client,null,200);
        assertThat(unchanged.path("revision").asText()).isEqualTo(originalRevision);
        assertThat(unchanged.path("paymentHoldActive").asBoolean()).isTrue();
        revision.put("confirmAgreementReset",true);
        JsonNode changed=call(PUT,"/inquiries/"+inquiry+"/proposal",coordinator,revision,200);
        assertThat(changed.path("status").asText()).isEqualTo("PROPOSAL_SENT");
        assertThat(changed.path("proposalVersion").asInt()).isEqualTo(2);
        assertThat(agreements.findById(inquiry)).isEmpty();
        assertThat(bookings.findByVenueId(venue.getId())).allSatisfy(row->assertThat(row.getStatus()).isEqualTo(VenueBooking.BookingStatus.CANCELLED));
        JsonNode history=call(GET,"/inquiries/"+inquiry+"/proposal-history",client,null,200);
        assertThat(history.size()).isEqualTo(1);assertThat(history.get(0).has("agreementArchive")).isFalse();
        call(PATCH,"/inquiries/"+inquiry+"/accept",client,Map.of("proposalVersion",1),409);
        call(PATCH,"/inquiries/"+inquiry+"/accept",client,Map.of("proposalVersion",2),200);
        call(POST,agreementPath(inquiry)+"/signature",client,Map.of("name","Client","revision",originalRevision,"consent",true),400);
        JsonNode event=convert(inquiry,200);
        assertThat(event.path("name").asText()).isEqualTo("Annual Health Conference");
    }

    @Test
    void tentativeVenueWarningsExcludeTheCurrentInquiryOnly() throws Exception {
        long accepted = acceptedInquiry();
        acceptedInquiry();
        String tentativePath = "/venues/tentative?start=" + date.minusDays(2) + "&end=" + date.plusDays(3);
        var tentative = call(GET, tentativePath, client, null, 200);
        assertThat(nodes(tentative)).filteredOn(row -> row.path("venueId").asLong() == venue.getId()).hasSize(2);
        String ownInquiryPath = tentativePath + "&excludeInquiryId=" + accepted;
        assertThat(nodes(call(GET, ownInquiryPath, client, null, 200)))
                .filteredOn(row -> row.path("venueId").asLong() == venue.getId()).hasSize(1);
        User other = user("other-tentative-client", Role.CLIENT);
        call(GET, ownInquiryPath, other, null, 403);
        assertThat(tentative.toString()).doesNotContain(client.getFullName());
        assertThat(bookings.findByVenueId(venue.getId())).isEmpty();
    }

    @Test
    void unmetRequestsAndOneTapFeedbackAreSavedAndTentativeRequestsDoNotBlock() throws Exception {
        User admin=user("demand-admin",Role.ADMIN);
        acceptedInquiry();
        var tentative=call(GET,"/venues/tentative?start="+date.minusDays(2)+"&end="+date.plusDays(3),client,null,200);
        assertThat(nodes(tentative)).anyMatch(row->row.path("venueId").asLong()==venue.getId());
        assertThat(tentative.toString()).doesNotContain(client.getFullName());
        assertThat(bookings.findByVenueId(venue.getId())).isEmpty();
        Map<String,Object> request=new java.util.HashMap<>();
        request.put("clientId",client.getId());request.put("clientName",client.getFullName());
        request.put("eventType","meeting");request.put("eventName","A very large meeting");
        request.put("eventDate",date.toString());request.put("expectedAttendees",2000000000);
        request.put("requestedCategories",List.of("tv"));
        assertThat(call(POST,"/inquiries",client,request,400).path("code").asText()).isEqualTo("INQUIRY_CAPACITY_EXCEEDED");
        request.put("expectedAttendees",150);
        JsonNode created=call(POST,"/inquiries",client,request,201);long id=created.path("id").asLong();
        assertThat(created.path("unmetNeeds").asText()).contains("tv");
        call(POST,"/inquiries/"+id+"/experience",client,Map.of("experience","GOOD"),200);
        call(POST,"/inquiries/"+id+"/experience",coordinator,Map.of("experience","POOR"),403);
        User other=user("other-feedback",Role.CLIENT);
        call(POST,"/inquiries/"+id+"/experience",other,Map.of("experience","POOR"),403);
        JsonNode report=call(GET,"/admin/dashboard/unmet-demand",admin,null,200);
        assertThat(nodes(report.path("requests"))).anyMatch(row->row.path("inquiryId").asLong()==id);
        call(GET,"/admin/dashboard/unmet-demand",client,null,403);
    }

    @Test
    void inactiveAccountCannotLogIn() throws Exception {
        User inactive = user("inactive-demo", Role.VENDOR);
        inactive.setPasswordHash("$2a$10$dJJpR6hKAkNAeF2taOXXoe5hG07oemMECVB4lAv/43F3a7Ur9frQC");
        inactive.setActive(false); users.saveAndFlush(inactive);
        http.perform(MockMvcRequestBuilders.post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("username", inactive.getUsername(), "password", "Admin@123"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void repeatedWrongPasswordsLockSignInForThatUsernameOnly() throws Exception {
        User target = user("lockout-demo", Role.CLIENT);
        target.setPasswordHash("$2a$10$dJJpR6hKAkNAeF2taOXXoe5hG07oemMECVB4lAv/43F3a7Ur9frQC");
        users.saveAndFlush(target);
        User bystander = user("lockout-bystander", Role.CLIENT);
        bystander.setPasswordHash("$2a$10$dJJpR6hKAkNAeF2taOXXoe5hG07oemMECVB4lAv/43F3a7Ur9frQC");
        users.saveAndFlush(bystander);

        for (int attempt = 1; attempt <= 4; attempt++) {
            signIn(target.getUsername(), "wrong-" + attempt).andExpect(status().isBadRequest());
        }
        signIn(target.getEmail(), "wrong-5")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        signIn(target.getUsername(), "Admin@123").andExpect(status().isTooManyRequests());
        signIn(target.getEmail(), "Admin@123").andExpect(status().isTooManyRequests());
        signIn(bystander.getUsername(), "Admin@123").andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions signIn(String username, String password) throws Exception {
        return http.perform(MockMvcRequestBuilders.post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("username", username, "password", password))));
    }

    @Test
    void vendorApplicationActivationAndPerformanceWorkThroughAuthorizedRoutes() throws Exception {
        User admin = user("vendor-admin", Role.ADMIN);
        String password = "Fixture-only-password";
        var application = Map.of("companyName", "Applicant " + run, "contactPerson", "Applicant",
                "email", "applicant-" + run + "@example.test", "phone", "0911000000",
                "serviceCategory", "av", "description", "Audio and video services", "password", password);
        var submitted = http.perform(MockMvcRequestBuilders.post("/api/v1/vendors/apply")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(application)))
                .andExpect(status().isCreated()).andReturn();
        JsonNode result = json.readTree(submitted.getResponse().getContentAsByteArray());
        assertThat(result.has("passwordHash")).isFalse();
        long applicationId = result.path("id").asLong();
        assertThat(users.findByUsername(result.path("username").asText())).isEmpty();
        String approvalPath = "/vendor-applications/" + applicationId + "/approve";
        call(POST, approvalPath, admin, null, 400);
        String verificationToken = vendorVerificationToken(application.get("email"));
        publicPost("/api/v1/vendor-applications/verify-email", Map.of("token", verificationToken, "password", "short"), 400);
        publicPost("/api/v1/vendor-applications/verify-email", Map.of("token", verificationToken, "password", password), 200);
        publicPost("/api/v1/vendor-applications/verify-email", Map.of("token", verificationToken, "password", password), 400);
        signIn(application.get("email"), password).andExpect(status().isForbidden());
        JsonNode approved = call(POST, approvalPath, admin, Map.of("documentsVerified", true), 200);
        assertThat(approved.path("emailVerifiedAt").isTextual()).isTrue();
        long id = approved.path("vendorId").asLong();
        User account = users.findByUsername(approved.path("username").asText()).orElseThrow();
        signIn(account.getEmail().toUpperCase(java.util.Locale.ROOT), password).andExpect(status().isOk());
        call(PATCH, "/vendors/" + id + "/toggle-active", coordinator, null, 403);
        call(PATCH, "/vendors/" + id + "/toggle-active", client, null, 403);
        assertThat(users.findById(account.getId()).orElseThrow().isActive()).isTrue();
        http.perform(MockMvcRequestBuilders.post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("username", account.getUsername(), "password", password))))
                .andExpect(status().isOk());
        assertThat(call(GET, "/vendors/" + id + "/performance", coordinator, null, 200)
                .path("completedAssignments").asLong()).isZero();
        call(GET, "/vendors/" + id + "/performance", client, null, 403);
        call(PATCH, "/vendors/" + id + "/toggle-active", admin, null, 200);
        assertThat(users.findById(account.getId()).orElseThrow().isActive()).isFalse();
        var creation = Map.of("username", "created-" + run, "email", "created-" + run + "@example.test",
                "password", password, "companyName", "Created " + run, "serviceCategory", "security");
        call(POST, "/vendors", coordinator, creation, 403);
        assertThat(call(POST, "/vendors", admin, creation, 201).path("serviceCategory").asText()).isEqualTo("security");
        assertVendorSetupEmail(creation.get("email"), "Your AICC vendor account is ready", creation.get("username"));
    }

    @Test
    void cancelledVenueRowsCanBeReusedForANewBooking() throws Exception {
        long first = acceptedInquiry();
        long firstEvent = convert(first, 200).path("id").asLong();
        var originalIds = bookings.findByEventId(firstEvent).stream().map(VenueBooking::getId).toList();
        assertThat(originalIds).hasSize(4);
        call(PATCH, "/events/" + firstEvent + "/status?status=CANCELLED", coordinator, null, 200);
        assertThat(bookings.findByEventId(firstEvent)).allSatisfy(row ->
                assertThat(row.getStatus()).isEqualTo(VenueBooking.BookingStatus.CANCELLED));
        long second = acceptedInquiry();
        long secondEvent = convert(second, 200).path("id").asLong();
        assertThat(bookings.findByEventId(secondEvent)).hasSize(4).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo(VenueBooking.BookingStatus.CONFIRMED);
            assertThat(originalIds).contains(row.getId());
        });
        assertThat(bookings.findByVenueId(venue.getId())).hasSize(4);
    }

    @Test
    void managementReviewExplainsBookingOutcomesWaitingPartiesAndCurrentOwnership() throws Exception {
        User admin = user("management-admin", Role.ADMIN);
        String path = "/admin/dashboard/booking-performance?days=30&reviewDays=7";
        call(GET, path, coordinator, null, 403);
        call(GET, "/admin/dashboard/booking-performance?days=2", admin, null, 400);
        int before = call(GET, path, admin, null, 200).path("bookings").size();
        vendor("Review AV", "av", 4.0, date.plusYears(1));
        vendor("Review Security", "security", 4.0, date.plusYears(1));
        long paid = acceptedInquiry();
        convert(paid, 200);
        date = date.plusDays(14);
        long pending = proposedInquiry();
        var transitions = managementHistory.findByReferenceTypeAndReferenceIdOrderByOccurredAtDesc("INQUIRY", Long.toString(pending));
        var proposalSent = transitions.stream().filter(change -> change.getToStatus() == EventStatus.PROPOSAL_SENT).findFirst().orElseThrow();
        jdbc.update("UPDATE transition_history SET occurred_at = ? WHERE id = ?",
                java.time.LocalDateTime.now().minusDays(9), proposalSent.getId());
        long unassigned = submittedInquiry();
        long old = submittedInquiry();
        jdbc.update("UPDATE inquiries SET created_at = ? WHERE id = ?", java.time.LocalDateTime.now().minusDays(200), old);
        JsonNode report = call(GET, path, admin, null, 200);
        assertThat(report.path("bookings").size()).isEqualTo(before + 3);
        assertThat(nodes(report.path("bookings"))).anySatisfy(row -> {
            assertThat(row.path("inquiryId").asLong()).isEqualTo(paid);
            assertThat(row.path("paidBooking").asBoolean()).isTrue();
            assertThat(row.path("coordinatorId").asLong()).isEqualTo(coordinator.getId());
            assertThat(row.path("waitingOn").asText()).isEqualTo("Vendor");
        });
        assertThat(nodes(report.path("bookings"))).anySatisfy(row -> {
            assertThat(row.path("inquiryId").asLong()).isEqualTo(pending);
            assertThat(row.path("waitingOn").asText()).isEqualTo("Client");
            assertThat(row.path("daysInStage").asLong()).isGreaterThanOrEqualTo(8);
            assertThat(row.path("review").asBoolean()).isTrue();
        });
        assertThat(nodes(report.path("bookings"))).anySatisfy(row -> {
            assertThat(row.path("inquiryId").asLong()).isEqualTo(unassigned);
            assertThat(row.path("coordinator").asText()).isEqualTo("Unassigned");
            assertThat(row.path("reviewReason").asText()).contains("No coordinator");
        });
        assertThat(nodes(report.path("bookings"))).noneMatch(row -> row.path("inquiryId").asLong() == old);
        assertThat(nodes(report.path("coordinators"))).anySatisfy(row -> {
            assertThat(row.path("id").asLong()).isEqualTo(coordinator.getId());
            assertThat(row.path("inquiries").asLong()).isEqualTo(2);
            assertThat(row.path("paidBookings").asLong()).isEqualTo(1);
            assertThat(row.path("waitingForClient").asLong()).isEqualTo(1);
        });
    }

    @Test
    void assistanceShowsCommittedActionsOnlyToTheCoordinatorHandlingTheWork() throws Exception {
        VendorActor first = vendor("First AV", "av", 5.0, date.plusYears(1));
        vendor("Backup AV", "av", 4.0, date.plusYears(1));
        vendor("Security", "security", 4.0, date.plusYears(1));
        long inquiry = acceptedInquiry();
        long event = convert(inquiry, 200).path("id").asLong();
        respond(currentOffer(event, "av"), first.user(), "DECLINED");
        assistanceChecklists.generateMissingTemplateTasks(event);
        String path = "/automatic-assistance";
        JsonNode overview = call(GET, path, coordinator, null, 200);
        assertThat(nodes(overview.path("activity"))).anyMatch(row -> row.path("title").asText().equals("A replacement vendor was selected"));
        assertThat(nodes(overview.path("activity")).stream().filter(row -> row.path("category").asText().equals("PREPARATION")).count()).isEqualTo(1);
        call(GET, path, client, null, 403);
        User outsider = user("assistance-outsider", Role.COORDINATOR);
        assertThat(nodes(call(GET, path, outsider, null, 200).path("activity"))).isEmpty();
        new org.springframework.transaction.support.TransactionTemplate(assistanceTransactions).executeWithoutResult(status -> {
            assistance.record(inquiries.findById(inquiry).orElseThrow(), event, "VENDORS", "Rolled back action", "Must not appear", false);
            status.setRollbackOnly();
        });
        assertThat(nodes(call(GET, path, coordinator, null, 200).path("activity")))
                .noneMatch(row -> row.path("title").asText().equals("Rolled back action"));
    }

    @Test
    void followupsRemindPauseEscalateAndStopWithoutChangingTheLifecycle() throws Exception {
        long inquiry = acceptedInquiry();
        java.time.Instant now = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        followups.process(inquiry, now);
        for (int attempt = 0; attempt < 2; attempt++) followups.process(inquiry, now.plus(java.time.Duration.ofHours(48)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getSentCount()).isEqualTo(1);
        call(PATCH, "/booking-followups/" + inquiry + "/pause", client, Map.of("paused", true), 403);
        User outsider = user("followup-outsider", Role.COORDINATOR);
        call(PATCH, "/booking-followups/" + inquiry + "/pause", outsider, Map.of("paused", true), 403);
        call(PATCH, "/booking-followups/" + inquiry + "/pause", coordinator, Map.of("paused", true), 200);
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(96)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getSentCount()).isEqualTo(1);
        call(PATCH, "/booking-followups/" + inquiry + "/pause", coordinator, Map.of("paused", false), 200);
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(97)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getSentCount()).isEqualTo(2);
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(146)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getEscalatedAt()).isNotNull();
        assertThat(inquiries.findById(inquiry).orElseThrow().getStatus()).isEqualTo(EventStatus.PROPOSAL_ACCEPTED);
        var agreement = agreements.findById(inquiry).orElseThrow();
        agreement.setClientSignedAt(now);
        agreements.saveAndFlush(agreement);
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(147)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getStage()).isEqualTo("Coordinator signature");
        assertThat(followupStates.findById(inquiry).orElseThrow().getSentCount()).isZero();
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(196)));
        assertThat(nodes(call(GET, "/notifications", coordinator, null, 200).path("items")))
                .anyMatch(item -> item.path("title").asText().equals("Booking follow-up: Coordinator signature"));
        agreement = agreements.findById(inquiry).orElseThrow();
        agreement.setCoordinatorSignedAt(now.plus(java.time.Duration.ofHours(196)));
        agreements.saveAndFlush(agreement);
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(197)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getStage()).isEqualTo("Payment receipt");
        agreement = agreements.findById(inquiry).orElseThrow();
        agreement.setReceiptUploadedAt(now);
        agreement.setRejectionReason("Upload the complete receipt");
        agreements.saveAndFlush(agreement);
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(198)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getStage()).isEqualTo("Replacement receipt");
        agreement = agreements.findById(inquiry).orElseThrow();
        agreement.setRejectionReason(null);
        agreements.saveAndFlush(agreement);
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(199)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getStage()).isEqualTo("Receipt verification");
        agreement = agreements.findById(inquiry).orElseThrow();
        agreement.setVerifiedAt(now);
        agreements.saveAndFlush(agreement);
        followups.process(inquiry, now.plus(java.time.Duration.ofHours(250)));
        assertThat(followupStates.findById(inquiry).orElseThrow().getSentCount()).isZero();
        assertThat(nodes(call(GET, "/booking-followups", coordinator, null, 200))).isEmpty();
    }

    @Test
    void coordinatorCanInspectVenueBlocksButOnlyAdminCanChangeThem() throws Exception {
        User admin = user("venue-admin", Role.ADMIN);
        String path = "/venues/" + venue.getId() + "/unavailable-dates";
        call(POST, path, admin, Map.of("date", date.toString(), "reason", "Maintenance"), 201);
        assertThat(nodes(call(GET, path, coordinator, null, 200)))
                .anyMatch(item -> item.path("reason").asText().equals("Maintenance"));
        call(GET, path, client, null, 403);
        call(POST, path, coordinator, Map.of("date", date.plusDays(1).toString(), "reason", "Maintenance"), 403);
    }

    @Test
    void dashboardAndVenueBookingsSerializeAfterRequestTransactionsClose() throws Exception {
        vendor("AV", "av", 4.0, date.plusYears(1));
        long event = convert(acceptedInquiry(), 200).path("id").asLong();
        JsonNode dashboard = call(GET, "/coordinator/action-required", coordinator, null, 200);
        assertThat(nodes(dashboard.path("needsCoordinatorEvents"))).anySatisfy(item -> {
            assertThat(item.path("id").asLong()).isEqualTo(event);
            assertThat(item.path("eventDate").asText()).isEqualTo(date.toString());
            assertThat(item.has("inquiry")).isFalse();
        });
        JsonNode booked = call(GET, "/venues/" + venue.getId() + "/bookings", coordinator, null, 200);
        assertThat(nodes(booked)).hasSize(4).allSatisfy(item -> {
            assertThat(item.path("eventId").asLong()).isEqualTo(event);
            assertThat(item.path("venueName").asText()).isEqualTo(venue.getName());
        });
        JsonNode clientEvent = call(GET, "/events/" + event, client, null, 200);
        assertThat(clientEvent.path("venue").asText()).isEqualTo(venue.getName());
        assertThat(clientEvent.path("endDate").asText()).isEqualTo(date.plusDays(1).toString());
    }

    @Test
    void adminVendorEditsPersistOnTheVendorRatherThanTheUserIdentifier() throws Exception {
        User admin = user("admin", Role.ADMIN);
        VendorActor actor = vendor("Original company", "av", 4.0, date.plusYears(1));
        long id = actor.vendor().getId();
        call(PUT, "/vendors/" + id, admin, Map.of("companyName", "Edited company " + run,
                "serviceCategory", "security", "description", "Updated services", "phone", "0912345678",
                "insuranceExpiryDate", date.plusYears(2).toString()), 200);
        JsonNode saved = call(GET, "/vendors/" + id, admin, null, 200);
        assertThat(saved.path("companyName").asText()).isEqualTo("Edited company " + run);
        assertThat(saved.path("serviceCategory").asText()).isEqualTo("security");
        assertThat(saved.path("description").asText()).isEqualTo("Updated services");
        assertThat(saved.path("active").asBoolean()).isTrue();
        assertThat(saved.path("userId").asLong()).isEqualTo(actor.user().getId());
        Map<String, Object> clearInsurance = new java.util.HashMap<>();
        clearInsurance.put("insuranceExpiryDate", null);
        call(PUT, "/vendors/" + id, admin, clearInsurance, 200);
        assertThat(call(GET, "/vendors/" + id, admin, null, 200).path("insuranceExpiryDate").isNull()).isTrue();
    }

    @Test
    void proposalConversionReplacementTasksRescheduleAndCompletionWorkAcrossRequests() throws Exception {
        VendorActor firstAv = vendor("First AV", "av", 5.0, date.plusYears(1));
        VendorActor nextAv = vendor("Replacement AV", "av", 4.0, date.plusYears(1));
        VendorActor security = vendor("Security", "security", 4.5, date.plusYears(1));
        VendorActor expiredAv = vendor("Expired AV", "av", 5.0, date.minusDays(1));
        long offersBefore = assignments.count();
        long inquiry = acceptedInquiry();
        JsonNode acceptedTimeline = call(GET, "/inquiries/" + inquiry + "/timeline", client, null, 200);
        assertThat(acceptedTimeline.path("proposalSent").asBoolean()).isTrue();
        assertThat(acceptedTimeline.path("venueHeld").asBoolean()).isFalse();
        assertThat(acceptedTimeline.path("eventConfirmed").asBoolean()).isFalse();

        JsonNode preview = call(GET, "/inquiries/" + inquiry + "/conversion-preview", coordinator, null, 200);
        assertThat(preview.path("venue").path("available").asBoolean()).isTrue();
        JsonNode avPreview = byCategory(preview.path("categories"), "av");
        assertThat(avPreview.path("candidates").get(0).path("vendorId").asLong()).isEqualTo(firstAv.vendor().getId());
        assertThat(nodes(avPreview.path("excludedCandidates"))).anySatisfy(candidate -> {
            assertThat(candidate.path("vendorId").asLong()).isEqualTo(expiredAv.vendor().getId());
            assertThat(candidate.path("reason").asText()).containsIgnoringCase("insurance");
        });
        assertThat(assignments.count()).isEqualTo(offersBefore);

        long event = convert(inquiry, 200).path("id").asLong();
        assertEventStatus(event, "AWAITING_VENDORS");
        JsonNode bookedTimeline = call(GET, "/inquiries/" + inquiry + "/timeline", client, null, 200);
        assertThat(bookedTimeline.path("venueHeld").asBoolean()).isTrue();
        assertThat(bookedTimeline.path("venueName").asText()).isEqualTo(venue.getName());
        assertThat(bookedTimeline.path("eventConfirmed").asBoolean()).isFalse();
        assertThat(call(GET, "/inquiries/" + inquiry, client, null, 200).path("event").path("id").asLong()).isEqualTo(event);
        assertThat(nodes(call(GET, "/inquiries", coordinator, null, 200)))
                .anySatisfy(item -> assertThat(item.path("id").asLong()).isEqualTo(inquiry));
        JsonNode listed = nodes(call(GET, "/events", coordinator, null, 200)).stream()
                .filter(item -> item.path("id").asLong() == event).findFirst().orElseThrow();
        assertThat(listed.path("clientName").asText()).isEqualTo(client.getFullName());
        assertThat(listed.path("eventDate").asText()).isEqualTo(date.toString());
        assertThat(listed.path("endDate").asText()).isEqualTo(date.plusDays(1).toString());
        assertThat(listed.path("venueId").asLong()).isEqualTo(venue.getId());
        assertThat(nodes(listed.path("requiredCategories"))).extracting(JsonNode::asText).containsExactly("av", "security");
        assertThat(bookings.findByEventId(event)).hasSize(4)
                .allSatisfy(booking -> assertThat(booking.getStatus()).isEqualTo(VenueBooking.BookingStatus.CONFIRMED));

        JsonNode initialTasks = checklist(event);
        assertThat(initialTasks.size()).isEqualTo(5);
        JsonNode hall = nodes(initialTasks).stream().filter(item -> item.path("itemName").asText().equals("Book main hall")).findFirst().orElseThrow();
        JsonNode avTask = nodes(initialTasks).stream().filter(item -> item.path("itemName").asText().equals("Arrange AV equipment")).findFirst().orElseThrow();
        long hallId = hall.path("id").asLong();
        LocalDate override = date.minusDays(5);
        call(PUT, "/checklists/" + hallId, coordinator,
                Map.of("itemName", "Coordinator venue review", "dueDate", override.toString()), 200);
        long dependent = call(POST, "/checklists", coordinator, Map.of("eventId", event,
                "itemName", "Client walkthrough", "ownerRole", "COORDINATOR", "dueDate", date.minusDays(2).toString(),
                "dependencyIds", List.of(hallId)), 201).path("id").asLong();
        JsonNode blocked = call(PATCH, "/checklists/" + dependent + "/complete", coordinator, null, 400);
        assertThat(blocked.path("code").asText()).isEqualTo("CHECKLIST_DEPENDENCIES_INCOMPLETE");
        call(PATCH, "/checklists/" + hallId + "/complete", coordinator, null, 200);
        call(PATCH, "/checklists/" + dependent + "/complete", coordinator, null, 200);
        JsonNode regenerated = call(POST, "/checklists/event/" + event + "/generate", coordinator, null, 200);
        assertThat(regenerated.size()).isEqualTo(6);
        assertThat(task(regenerated, hallId).path("itemName").asText()).isEqualTo("Coordinator venue review");
        assertThat(task(regenerated, hallId).path("dueDate").asText()).isEqualTo(override.toString());
        assertThat(task(regenerated, dependent).path("isComplete").asBoolean()).isTrue();

        JsonNode declined = currentOffer(event, "av");
        assertThat(declined.path("vendorId").asLong()).isEqualTo(firstAv.vendor().getId());
        assertThat(json.readTree(declined.path("decisionSnapshot").asText()).path("considered").size()).isPositive();
        respond(declined, firstAv.user(), "DECLINED");
        JsonNode replacement = currentOffer(event, "av");
        assertThat(replacement.path("id").asLong()).isNotEqualTo(declined.path("id").asLong());
        assertThat(replacement.path("vendorId").asLong()).isEqualTo(nextAv.vendor().getId());
        assertThat(replacement.path("status").asText()).isEqualTo("PENDING");
        assertThat(task(offers(event), declined.path("id").asLong()).path("status").asText()).isEqualTo("DECLINED");
        respond(currentOffer(event, "security"), security.user(), "ACCEPTED");
        assertEventStatus(event, "AWAITING_VENDORS");
        respond(replacement, nextAv.user(), "ACCEPTED");
        assertEventStatus(event, "CONFIRMED");
        JsonNode readiness = call(GET, "/events/" + event + "/readiness", coordinator, null, 200);
        assertThat(readiness.path("readinessPercentage").asInt()).isEqualTo(86); // 30 + 50 + floor(2/6 * 20)

        LocalDate newDate = date.plusDays(7);
        JsonNode impact = call(GET, "/events/" + event + "/impact?newDate=" + newDate, coordinator, null, 200);
        assertThat(impact.path("venueAvailable").asBoolean()).isTrue();
        assertThat(impact.path("needsReconfirmation").size()).isEqualTo(2);
        JsonNode changed = call(PUT, "/events/" + event + "/date?newDate=" + newDate, coordinator, null, 200);
        assertNotice(client, "Your event dates changed", "/client/events/" + event);
        assertNotice(coordinator, "Event dates changed", "/coordinator/events/" + event);
        assertThat(changed.path("eventDate").asText()).isEqualTo(newDate.toString());
        assertThat(changed.path("endDate").asText()).isEqualTo(newDate.plusDays(1).toString());
        assertThat(changed.path("status").asText()).isEqualTo("AWAITING_VENDORS");
        assertThat(bookings.findByEventId(event).stream().filter(booking -> booking.getStatus() == VenueBooking.BookingStatus.CONFIRMED)
                .map(VenueBooking::getBookingDate).toList()).containsExactlyInAnyOrder(
                        newDate.minusDays(1), newDate, newDate.plusDays(1), newDate.plusDays(2));
        JsonNode rescheduledTasks = checklist(event);
        assertThat(task(rescheduledTasks, hallId).path("dueDate").asText()).isEqualTo(override.toString());
        assertThat(task(rescheduledTasks, dependent).path("dueDate").asText()).isEqualTo(date.minusDays(2).toString());
        assertThat(task(rescheduledTasks, avTask.path("id").asLong()).path("dueDate").asText()).isEqualTo(newDate.minusDays(14).toString());
        assertThat(task(rescheduledTasks, dependent).path("isComplete").asBoolean()).isTrue();
        respond(currentOffer(event, "av"), nextAv.user(), "ACCEPTED");
        respond(currentOffer(event, "security"), security.user(), "ACCEPTED");
        for (JsonNode task : nodes(checklist(event))) {
            if (!task.path("isComplete").asBoolean()) call(PATCH, "/checklists/" + task.path("id").asLong() + "/complete", coordinator, null, 200);
        }
        assertThat(call(GET, "/events/" + event + "/readiness", coordinator, null, 200).path("readinessPercentage").asInt()).isEqualTo(100);
        call(PATCH, "/events/" + event + "/status?status=COMPLETED", coordinator, null, 200);
        assertThat(currentOffer(event, "av").path("status").asText()).isEqualTo("COMPLETED");
        assertThat(currentOffer(event, "security").path("status").asText()).isEqualTo("COMPLETED");
        assertNotice(nextAv.user(), "Your event assignment is complete", "/vendor/assignments/" + replacement.path("id").asLong());
        long reviewedAssignment = currentOffer(event, "av").path("id").asLong();
        String ratePath = "/assignments/" + reviewedAssignment + "/rate";
        call(POST, ratePath, user("unrelated-reviewer", Role.CLIENT), Map.of("rating", 5), 403);
        JsonNode review = call(POST, ratePath, client, Map.of("rating", 4, "comment", "Clear audio throughout"), 200);
        assertThat(review.path("vendorRating").asInt()).isEqualTo(4);
        assertThat(nodes(call(GET, "/assignments/event/" + event, client, null, 200))).anySatisfy(row -> {
            assertThat(row.path("id").asLong()).isEqualTo(reviewedAssignment);
            assertThat(row.path("vendorRating").asInt()).isEqualTo(4);
            assertThat(row.path("vendorRatingComment").asText()).isEqualTo("Clear audio throughout");
        });
        call(PATCH, "/events/" + event + "/status?status=CANCELLED", coordinator, null, 400);
        assertEventStatus(event, "COMPLETED");
        JsonNode history = call(GET, "/history/event/" + event, coordinator, null, 200);
        assertThat(nodes(history).stream().filter(entry -> entry.path("toStatus").asText().equals("CONFIRMED")).count()).isEqualTo(2);
        assertThat(nodes(history)).anySatisfy(entry -> {
            assertThat(entry.path("toStatus").asText()).isEqualTo("COMPLETED");
            assertThat(entry.path("performedByUsername").asText()).isEqualTo(coordinator.getUsername());
        });
        JsonNode trail = call(GET, "/events/" + event + "/vendor-trail", coordinator, null, 200);
        assertThat(byCategory(trail.path("categories"), "av").path("attempts").size()).isEqualTo(2);

        String reportsPath = "/events/" + event + "/reports";
        Map<String, Object> clientIncident = Map.of(
                "vendorId", nextAv.vendor().getId(), "incidentType", "NO_SHOW", "notes", "Crew never arrived");
        User outsider = user("unrelated-reporter", Role.CLIENT);
        call(POST, "/events/" + event + "/report", outsider, clientIncident, 403);
        call(POST, "/events/" + event + "/report", security.user(), clientIncident, 403);
        call(POST, "/events/" + event + "/report", coordinator, clientIncident, 403);
        JsonNode submitted = call(POST, "/events/" + event + "/report", client, clientIncident, 200);
        long submittedId = submitted.path("id").asLong();
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING");
        assertThat(submitted.path("source").asText()).isEqualTo("CLIENT_REPORT");
        assertThat(nodes(call(GET, reportsPath, client, null, 200))).anyMatch(row -> row.path("id").asLong() == submittedId);
        call(GET, reportsPath, outsider, null, 403);
        call(GET, reportsPath, security.user(), null, 403);
        assertThat(nodes(call(GET, reportsPath, coordinator, null, 200))).anyMatch(row -> row.path("id").asLong() == submittedId);
        assertThat(nodes(call(GET, "/incidents/pending", coordinator, null, 200))).anyMatch(row -> row.path("id").asLong() == submittedId);
        call(GET, "/incidents", client, null, 403);
        JsonNode confirmed = call(POST, "/incidents/" + submittedId + "/confirm", coordinator, null, 200);
        assertThat(confirmed.path("status").asText()).isEqualTo("CONFIRMED");
        assertThat(nodes(call(GET, "/incidents/pending", coordinator, null, 200)))
                .noneMatch(row -> row.path("id").asLong() == submittedId);
        assertThat(nodes(call(GET, "/incidents?status=CONFIRMED", coordinator, null, 200)))
                .anyMatch(row -> row.path("id").asLong() == submittedId);
        assertThat(nodes(call(GET, "/incidents", user("report-admin", Role.ADMIN), null, 200)))
                .anyMatch(row -> row.path("id").asLong() == submittedId);
        JsonNode coordinatorReport = call(POST, "/incidents/coordinator-report", coordinator, Map.of(
                "eventId", event, "vendorId", security.vendor().getId(),
                "incidentType", "LATE", "notes", "Arrived 90 minutes late"), 200);
        assertThat(coordinatorReport.path("status").asText()).isEqualTo("CONFIRMED");
        assertThat(coordinatorReport.path("source").asText()).isEqualTo("COORDINATOR_REPORT");
        assertThat(nodes(call(GET, "/incidents?status=CONFIRMED", coordinator, null, 200)))
                .anyMatch(row -> row.path("id").asLong() == coordinatorReport.path("id").asLong());
        assertThat(nodes(call(GET, reportsPath, coordinator, null, 200)))
                .extracting(row -> row.path("incidentType").asText()).contains("NO_SHOW", "LATE");
    }

    @Test
    void anOfferThatExpiresAfterTheEventGoesToTheCoordinatorInsteadOfAnotherVendor() throws Exception {
        vendor("AV One", "av", 5.0, date.plusYears(1));
        vendor("AV Two", "av", 4.0, date.plusYears(1));
        vendor("Available Security", "security", 4.0, date.plusYears(1));
        long event = convert(acceptedInquiry(), 200).path("id").asLong();
        long inquiry = jdbc.queryForObject("SELECT inquiry_id FROM events WHERE id = ?", Long.class, event);
        jdbc.update("UPDATE inquiries SET event_date = ?, end_date = ? WHERE id = ?",
                java.sql.Date.valueOf(LocalDate.now().minusDays(10)), java.sql.Date.valueOf(LocalDate.now().minusDays(5)), inquiry);
        var offer = assignments.findById(currentOffer(event, "av").path("id").asLong()).orElseThrow();
        offer.setExpiresAt(java.time.LocalDateTime.now().minusMinutes(1));
        assignments.saveAndFlush(offer);

        assertThat(vendorService.expireStaleOffers()).isEqualTo(1);

        assertEventStatus(event, "NEEDS_COORDINATOR");
        assertThat(nodes(offers(event)).stream().filter(item -> item.path("serviceCategory").asText().equals("av"))
                .map(item -> item.path("status").asText())).containsExactly("EXPIRED");
        assertThat(nodes(call(GET, "/notifications", coordinator, null, 200).path("items")))
                .anyMatch(item -> item.path("message").asText().contains("event dates have passed"));
        assertThat(vendorService.expireStaleOffers()).isZero();
    }

    @Test
    void declinesAndExpiryTryOnlyThreeRankedBackupsAndNotifyTheAssignedCoordinator() throws Exception {
        List<VendorActor> ranked = List.of(
                vendor("AV One", "av", 5.0, date.plusYears(1)), vendor("AV Two", "av", 4.0, date.plusYears(1)),
                vendor("AV Three", "av", 3.0, date.plusYears(1)), vendor("AV Four", "av", 2.0, date.plusYears(1)),
                vendor("AV Five", "av", 1.0, date.plusYears(1)), vendor("AV Six", "av", 0.5, date.plusYears(1)));
        vendor("Available Security", "security", 4.0, date.plusYears(1));
        long event = convert(acceptedInquiry(), 200).path("id").asLong();
        for (int index = 0; index < 4; index++) {
            assertEventStatus(event, "AWAITING_VENDORS");
            JsonNode offer = currentOffer(event, "av");
            assertThat(offer.path("status").asText()).isEqualTo("PENDING");
            assertThat(offer.path("vendorId").asLong()).isEqualTo(ranked.get(index).vendor().getId());
            if (index == 1) {
                var expiredOffer = assignments.findById(offer.path("id").asLong()).orElseThrow();
                expiredOffer.setExpiresAt(java.time.LocalDateTime.now().minusMinutes(1));
                assignments.saveAndFlush(expiredOffer);
                call(PATCH, "/assignments/" + offer.path("id").asLong() + "/respond", ranked.get(index).user(),
                        Map.of("response", "ACCEPTED"), 400);
                assertThat(vendorService.expireStaleOffers()).isEqualTo(1);
                assertNotice(ranked.get(index).user(), "Your vendor offer expired",
                        "/vendor/assignments/" + offer.path("id").asLong());
                assertNotice(coordinator, "A vendor offer expired", "/coordinator/events/" + event);
            } else {
                respond(offer, ranked.get(index).user(), "DECLINED");
            }
        }
        assertEventStatus(event, "NEEDS_COORDINATOR");
        assertThat(call(POST, "/assignments/event/" + event + "/auto", coordinator, null, 200).size()).isZero();
        assertThat(nodes(offers(event)).stream().filter(item -> item.path("serviceCategory").asText().equals("av"))
                .map(item -> item.path("status").asText())).containsExactlyInAnyOrder("DECLINED", "EXPIRED", "DECLINED", "DECLINED");
        assertThat(nodes(call(GET, "/notifications", coordinator, null, 200).path("items")))
                .anyMatch(item -> item.path("title").asText().equals("Vendor service needs coordinator action")
                        && item.path("path").asText().equals("/coordinator/events/" + event)
                        && item.path("message").asText().contains("three automatic backup offers"));
        User outsider = user("other-coordinator", Role.COORDINATOR);
        String manual = "/assignments/event/" + event + "/manual";
        var request = Map.of("category", "av", "vendorId", ranked.get(4).vendor().getId(), "reason", "Confirmed availability by phone");
        call(POST, manual, outsider, request, 409);
        call(POST, manual, coordinator, request, 200);
        assertEventStatus(event, "AWAITING_VENDORS");
        respond(currentOffer(event, "av"), ranked.get(4).user(), "DECLINED");
        assertEventStatus(event, "NEEDS_COORDINATOR");
        assertThat(currentOffer(event, "av").path("vendorId").asLong()).isEqualTo(ranked.get(4).vendor().getId());
    }

    @Test
    void exhaustedPoolCanBeResolvedAndCancellationReleasesCommitments() throws Exception {
        VendorActor av = vendor("Only AV", "av", 4.0, date.plusYears(1));
        VendorActor firstSecurity = vendor("First Security", "security", 4.0, date.plusYears(1));
        long inquiry = acceptedInquiry();
        long event = convert(inquiry, 200).path("id").asLong();
        assertEventStatus(event, "AWAITING_VENDORS");
        respond(currentOffer(event, "av"), av.user(), "ACCEPTED");
        JsonNode declined = currentOffer(event, "security");
        respond(declined, firstSecurity.user(), "DECLINED");
        assertEventStatus(event, "NEEDS_COORDINATOR");
        assertThat(currentOffer(event, "security").path("status").asText()).isEqualTo("DECLINED");
        VendorActor lateVendor = vendor("New Security", "security", 4.0, date.plusYears(1));
        String path = "/assignments/event/" + event + "/manual";
        call(POST, path, coordinator, Map.of("vendorId", lateVendor.vendor().getId(), "category", "security", "reason", ""), 400);
        assertThat(currentOffer(event, "security").path("status").asText()).isEqualTo("DECLINED");
        call(POST, path, coordinator, Map.of("vendorId", lateVendor.vendor().getId(), "category", "security",
                "reason", "New eligible vendor reviewed by coordinator"), 200);
        assertEventStatus(event, "AWAITING_VENDORS");
        assertThat(nodes(offers(event)).stream().filter(item -> item.path("serviceCategory").asText().equals("security")
                && item.path("status").asText().equals("PENDING")).count()).isEqualTo(1);
        respond(currentOffer(event, "security"), lateVendor.user(), "ACCEPTED");
        assertEventStatus(event, "CONFIRMED");
        call(PATCH, "/events/" + event + "/status?status=CANCELLED", coordinator, null, 200);
        JsonNode cancelledTimeline = call(GET, "/inquiries/" + inquiry + "/timeline", client, null, 200);
        assertThat(cancelledTimeline.path("venueHeld").asBoolean()).isFalse();
        assertThat(cancelledTimeline.path("vendorsConfirmed").asBoolean()).isFalse();
        assertThat(cancelledTimeline.path("eventConfirmed").asBoolean()).isFalse();
        assertThat(currentOffer(event, "av").path("status").asText()).isEqualTo("CANCELLED");
        assertThat(currentOffer(event, "security").path("status").asText()).isEqualTo("CANCELLED");
        assertNotice(lateVendor.user(), "Your event assignment was cancelled",
                "/vendor/assignments/" + currentOffer(event, "security").path("id").asLong());
        assertThat(task(offers(event), declined.path("id").asLong()).path("status").asText()).isEqualTo("DECLINED");
        assertThat(bookings.findByEventId(event)).isNotEmpty()
                .allSatisfy(booking -> assertThat(booking.getStatus()).isEqualTo(VenueBooking.BookingStatus.CANCELLED));
        JsonNode history = call(GET, "/history/event/" + event, coordinator, null, 200);
        assertThat(nodes(history)).anySatisfy(entry -> {
            assertThat(entry.path("toStatus").asText()).isEqualTo("CANCELLED");
            assertThat(entry.path("performedByUsername").asText()).isEqualTo(coordinator.getUsername());
        });
    }

    @Test
    void conversionRechecksVenueAndRollsBackEveryNewRecordOnConflict() throws Exception {
        vendor("AV", "av", 4.0, date.plusYears(1));
        vendor("Security", "security", 4.0, date.plusYears(1));
        long first = acceptedInquiry();
        long second = acceptedInquiry(); // Both proposals were prepared before the venue was reserved.
        String firstReceipt = signAndUpload(first);
        expireContractHolds(first);
        String secondReceipt = signAndUpload(second);
        expireContractHolds(second);
        long firstEvent = call(POST, agreementPath(first) + "/receipt/verify", coordinator,
                Map.of("receiptUploadedAt", firstReceipt), 200).path("id").asLong();
        long eventCount = events.count(), taskCount = tasks.count(), offerCount = assignments.count();
        JsonNode failure = call(POST, agreementPath(second) + "/receipt/verify", coordinator,
                Map.of("receiptUploadedAt", secondReceipt), 409);
        assertThat(failure.path("code").asText()).isEqualTo("VENUE_CONFLICT");
        assertThat(events.findByInquiryId(second)).isEmpty();
        assertThat(events.count()).isEqualTo(eventCount);
        assertThat(tasks.count()).isEqualTo(taskCount);
        assertThat(assignments.count()).isEqualTo(offerCount);
        assertThat(inquiries.findById(second).orElseThrow().getStatus()).isEqualTo(EventStatus.PROPOSAL_ACCEPTED);
        JsonNode ownerAfterRollback = call(GET, "/inquiries/" + second + "/coordinator", coordinator, null, 200);
        assertThat(ownerAfterRollback.path("coordinator").path("id").asLong()).isEqualTo(coordinator.getId());
        assertThat(nodes(ownerAfterRollback.path("history"))).hasSize(1);
        assertThat(bookings.findByEventId(firstEvent)).hasSize(4)
                .allSatisfy(booking -> assertThat(booking.getStatus()).isEqualTo(VenueBooking.BookingStatus.CONFIRMED));
    }

    @Test
    void missingInitialServiceRemainsUnreadyUntilCoordinatorSendsAnOffer() throws Exception {
        VendorActor av = vendor("Available AV", "av", 4.0, date.plusYears(1));
        long event = convert(acceptedInquiry(), 200).path("id").asLong();
        assertEventStatus(event, "NEEDS_COORDINATOR");
        assertThat(offers(event).size()).isEqualTo(1);
        respond(currentOffer(event, "av"), av.user(), "ACCEPTED");
        assertEventStatus(event, "NEEDS_COORDINATOR");
        JsonNode readiness = call(GET, "/events/" + event + "/readiness", coordinator, null, 200);
        assertThat(readiness.path("totalRequiredVendors").asInt()).isEqualTo(2);
        assertThat(readiness.path("confirmedVendors").asInt()).isEqualTo(1);
        assertThat(readiness.path("readinessPercentage").asInt()).isEqualTo(55);

        VendorActor security = vendor("New Security", "security", 4.0, date.plusYears(1));
        call(POST, "/assignments/event/" + event + "/manual", coordinator,
                Map.of("vendorId", security.vendor().getId(), "category", "security", "reason", "Reviewed newly available security vendor"), 200);
        assertEventStatus(event, "AWAITING_VENDORS");
        respond(currentOffer(event, "security"), security.user(), "ACCEPTED");
        assertEventStatus(event, "CONFIRMED");
    }

    @Test
    void simultaneousConversionsForTheSameVenueHaveOneWinnerAndNoOrphanedRecords() throws Exception {
        vendor("AV", "av", 4.0, date.plusYears(1));
        vendor("Security", "security", 4.0, date.plusYears(1));
        long first = acceptedInquiry(), second = acceptedInquiry();
        long eventCount = events.count(), taskCount = tasks.count(), offerCount = assignments.count();
        String firstReceipt = signAndUpload(first);
        expireContractHolds(first);
        String secondReceipt = signAndUpload(second);
        expireContractHolds(second);
        var receipts = Map.of(first, firstReceipt, second, secondReceipt);
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> attempts = List.of(first, second).stream().map(inquiry -> executor.submit(() -> {
                start.await();
                return http.perform(MockMvcRequestBuilders.post("/api/v1/inquiries/{id}/booking-agreement/receipt/verify", inquiry)
                        .header("Authorization", "Bearer " + jwt.generateJwtToken(coordinator.getUsername(), coordinator.getRole().name()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("receiptUploadedAt", receipts.get(inquiry))))).andReturn();
            })).toList();
            start.countDown();
            MvcResult firstResult = attempts.get(0).get(20, TimeUnit.SECONDS);
            MvcResult secondResult = attempts.get(1).get(20, TimeUnit.SECONDS);
            assertThat(List.of(firstResult.getResponse().getStatus(), secondResult.getResponse().getStatus()))
                    .containsExactlyInAnyOrder(200, 409);
            MvcResult failed = firstResult.getResponse().getStatus() == 409 ? firstResult : secondResult;
            assertThat(json.readTree(failed.getResponse().getContentAsByteArray()).path("code").asText()).isEqualTo("VENUE_CONFLICT");
            assertThat(events.count()).isEqualTo(eventCount + 1);
            assertThat(tasks.count()).isEqualTo(taskCount + 5);
            assertThat(assignments.count()).isEqualTo(offerCount + 2);
            assertThat(List.of(events.findByInquiryId(first).isPresent(), events.findByInquiryId(second).isPresent()))
                    .containsExactlyInAnyOrder(true, false);
            assertThat(bookings.findByVenueId(venue.getId())).hasSize(4)
                    .allSatisfy(booking -> assertThat(booking.getStatus()).isEqualTo(VenueBooking.BookingStatus.CONFIRMED));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void requestChangesKeepsProposalEditableButFinalRejectionLocksConversion() throws Exception {
        long inquiry = proposedInquiry();
        http.perform(MockMvcRequestBuilders.patch("/api/v1/inquiries/{id}/reject", inquiry)
                        .param("reason", "Please revise the price")
                        .header("Authorization", "Bearer " + jwt.generateJwtToken(client.getUsername(), client.getRole().name())))
                .andExpect(status().isOk());
        JsonNode feedback = call(GET, "/inquiries/" + inquiry, client, null, 200);
        assertThat(feedback.path("status").asText()).isEqualTo("PROPOSAL_SENT");
        assertThat(feedback.path("requirements").asText()).contains("Please revise the price");
        call(PUT, "/inquiries/" + inquiry + "/proposal", coordinator, proposal(), 200);
        call(PATCH, "/inquiries/" + inquiry + "/reject", client, null, 200);
        call(PUT, "/inquiries/" + inquiry + "/proposal", coordinator, proposal(), 400);
        call(PATCH, "/inquiries/" + inquiry + "/accept", client, null, 400);
        call(POST, "/inquiries/" + inquiry + "/convert", coordinator, Map.of("name", "Rejected event"), 400);
        assertThat(events.findByInquiryId(inquiry)).isEmpty();
        assertThat(call(GET, "/inquiries/" + inquiry, client, null, 200).path("status").asText()).isEqualTo("PROPOSAL_REJECTED");
    }

    @Test
    void vendorOfferListsAndDetailIncludeTheHandlerAfterTheServiceTransactionCloses() throws Exception {
        VendorActor supplier = vendor("Portal AV", "av", 4.0, date.plusYears(1));
        long event = convert(acceptedInquiry(), 200).path("id").asLong();
        JsonNode offer = currentOffer(event, "av");
        long vendorId = offer.path("vendorId").asLong();
        for (String path : List.of("/assignments/me", "/vendors/" + vendorId + "/assignments",
                "/vendors/" + vendorId + "/pending")) {
            assertThat(nodes(call(GET, path, supplier.user(), null, 200))).anySatisfy(item -> {
                assertThat(item.path("id").asLong()).isEqualTo(offer.path("id").asLong());
                assertThat(item.path("coordinator").path("name").asText()).isEqualTo(coordinator.getFullName());
            });
        }
        JsonNode detail = call(GET, "/assignments/me/" + offer.path("id").asLong(), supplier.user(), null, 200);
        assertThat(detail.path("coordinator").path("id").asLong()).isEqualTo(coordinator.getId());
        assertThat(detail.path("eventVenue").asText()).isEqualTo(venue.getName());
        assertThat(detail.path("eventClientName").asText()).isEqualTo(client.getFullName());
        assertThat(detail.path("expectedAttendees").asInt()).isEqualTo(150);
        assertThat(detail.path("eventStatus").asText()).isEqualTo(events.findById(event).orElseThrow().getStatus().name());
    }

    @Test
    void initialProposalChoiceStillReceivesThreeAutomaticBackupsAfterDecline() throws Exception {
        assertProposalChoiceBackups(false);
    }

    @Test
    void previouslyRecordedProposalChoicesStillReceiveAutomaticBackups() throws Exception {
        assertProposalChoiceBackups(true);
    }

    private void assertProposalChoiceBackups(boolean legacy) throws Exception {
        var candidates = new java.util.ArrayList<VendorActor>();
        for (int index = 0; index < 4; index++) {
            candidates.add(vendor("Proposal backup " + index, "av", 4.0, date.plusYears(1)));
        }
        VendorActor preferred = vendor("Proposal choice", "av", 4.0, date.plusYears(1));
        candidates.add(preferred);
        long inquiry = submittedInquiry();
        var chosen = new java.util.HashMap<>(proposal());
        chosen.put("categories", List.of("av"));
        chosen.put("vendorShortlist", Map.of("av", List.of(preferred.vendor().getId())));
        call(POST, "/inquiries/" + inquiry + "/proposal", coordinator, chosen, 200);
        call(PATCH, "/inquiries/" + inquiry + "/accept", client, Map.of(), 200);
        long event = convert(inquiry, 200).path("id").asLong();
        JsonNode initial = currentOffer(event, "av");
        assertThat(initial.path("vendorId").asLong()).isEqualTo(preferred.vendor().getId());
        assertThat(initial.path("selectionReason").asText()).isEqualTo("PROPOSAL_PREFERRED");
        if (legacy) jdbc.update("UPDATE vendor_assignments SET selection_reason = 'COORDINATOR_MANUAL' WHERE id = ?",
                initial.path("id").asLong());
        respond(initial, preferred.user(), "DECLINED");
        for (int backup = 0; backup < 3; backup++) {
            JsonNode next = currentOffer(event, "av");
            assertThat(next.path("status").asText()).isEqualTo("PENDING");
            VendorActor actor = candidates.stream().filter(v -> v.vendor().getId().equals(next.path("vendorId").asLong()))
                    .findFirst().orElseThrow();
            respond(next, actor.user(), "DECLINED");
        }
        assertThat(nodes(offers(event))).hasSize(4);
        assertThat(events.findById(event).orElseThrow().getStatus()).isEqualTo(EventStatus.NEEDS_COORDINATOR);
    }

    @Test
    void venueOnlyBookingIsConfirmedAndCanBeCancelledOrCompleted() throws Exception {
        long cancelled = venueOnlyEvent();
        assertEventStatus(cancelled, "CONFIRMED");
        assertThat(nodes(call(GET, "/history/event/" + cancelled, coordinator, null, 200))).anySatisfy(entry -> {
            assertThat(entry.path("fromStatus").asText()).isEqualTo("EVENT_CREATED");
            assertThat(entry.path("toStatus").asText()).isEqualTo("CONFIRMED");
        });
        call(PATCH, "/events/" + cancelled + "/status?status=CANCELLED", coordinator, null, 200);
        assertThat(bookings.findByEventId(cancelled)).isNotEmpty()
                .allSatisfy(row -> assertThat(row.getStatus()).isEqualTo(VenueBooking.BookingStatus.CANCELLED));

        // The released days can be booked again, and this event runs to its normal end.
        long completed = venueOnlyEvent();
        finishTasks(completed);
        call(PATCH, "/events/" + completed + "/status?status=COMPLETED", coordinator, null, 200);
        assertEventStatus(completed, "COMPLETED");
    }

    @Test
    void completionWaitsForEveryTaskAndEndedEventsWithOpenTasksNotifyTheCoordinatorOnce() throws Exception {
        long event = venueOnlyEvent();
        JsonNode refused = call(PATCH, "/events/" + event + "/status?status=COMPLETED", coordinator, null, 400);
        assertThat(refused.path("code").asText()).isEqualTo("EVENT_TASKS_INCOMPLETE");
        assertThat(refused.path("message").asText()).contains("Arrange AV equipment");
        assertEventStatus(event, "CONFIRMED");

        long inquiry = events.findById(event).orElseThrow().getInquiry().getId();
        jdbc.update("update inquiries set event_date = ?, end_date = ? where id = ?",
                LocalDate.now().minusDays(2), LocalDate.now().minusDays(1), inquiry);
        workflowScheduler.autoCompletePastEvents();
        workflowScheduler.autoCompletePastEvents();
        assertEventStatus(event, "CONFIRMED");
        assertThat(nodes(call(GET, "/notifications", coordinator, null, 200).path("items")).stream()
                .filter(item -> item.path("title").asText().equals("Finish the tasks to close this event"))).hasSize(1);

        finishTasks(event);
        workflowScheduler.autoCompletePastEvents();
        assertEventStatus(event, "COMPLETED");
    }

    @Test
    void coordinatorCannotConfirmAnEventBeforeEveryServiceHasAVendor() throws Exception {
        long event = convert(acceptedInquiry(), 200).path("id").asLong();
        assertEventStatus(event, "NEEDS_COORDINATOR");
        JsonNode refused = call(PATCH, "/events/" + event + "/status?status=CONFIRMED", coordinator, null, 400);
        assertThat(refused.path("code").asText()).isEqualTo("VENDOR_COVERAGE_INCOMPLETE");
        assertThat(refused.path("message").asText()).contains("av", "security");
        assertEventStatus(event, "NEEDS_COORDINATOR");
    }

    @Test
    void changingABookedDateRequiresBothPartiesToSignAndKeepsTheOriginalAgreement() throws Exception {
        long event = venueOnlyEvent();
        long inquiry = events.findById(event).orElseThrow().getInquiry().getId();
        String path = agreementPath(inquiry) + "/amendments";
        String originalTerms = agreements.findById(inquiry).orElseThrow().getTermsSnapshot();
        assertThat(call(GET, path, client, null, 200)).isEmpty();

        LocalDate newDate = date.plusDays(7);
        call(PUT, "/events/" + event + "/date?newDate=" + newDate, coordinator, null, 200);
        assertNotice(client, "Sign your updated booking agreement", "/client/inquiries/" + inquiry);
        assertNotice(coordinator, "Sign your updated booking agreement", "/coordinator/inquiries/" + inquiry);
        JsonNode update = call(GET, path, client, null, 200).get(0);
        assertThat(update.path("state").asText()).isEqualTo("AWAITING_SIGNATURES");
        assertThat(update.path("canSign").asBoolean()).isTrue();
        assertThat(update.path("previousTerms").path("eventDate").asText()).isEqualTo(date.toString());
        assertThat(update.path("terms").path("eventDate").asText()).isEqualTo(newDate.toString());
        assertThat(update.path("terms").path("bookedFrom").asText()).isEqualTo(newDate.minusDays(1).toString());
        assertThat(update.path("terms").path("totalEtb").asInt()).isEqualTo(120000);

        String sign = path + "/" + update.path("id").asLong() + "/signature";
        String revision = update.path("revision").asText();
        call(GET, path, user("amendment-outsider", Role.CLIENT), null, 403);
        call(POST, sign, user("amendment-other-coordinator", Role.COORDINATOR),
                Map.of("name", "Not assigned", "revision", revision, "consent", true), 403);
        call(POST, sign, client, Map.of("name", "Client", "revision", revision, "consent", false), 400);
        call(POST, sign, client, Map.of("name", "Client", "revision", "old-revision", "consent", true), 400);

        JsonNode clientSigned = call(POST, sign, client, Map.of("name", "Client", "revision", revision, "consent", true), 200);
        assertThat(clientSigned.path("state").asText()).isEqualTo("AWAITING_SIGNATURES");
        assertThat(clientSigned.path("canSign").asBoolean()).isFalse();
        JsonNode bothSigned = call(POST, sign, coordinator,
                Map.of("name", "Coordinator", "revision", revision, "consent", true), 200);
        assertThat(bothSigned.path("state").asText()).isEqualTo("SIGNED");
        assertNotice(client, "Updated booking agreement signed", "/client/inquiries/" + inquiry);
        assertThat(agreements.findById(inquiry).orElseThrow().getTermsSnapshot()).isEqualTo(originalTerms);
        assertThat(call(GET, agreementPath(inquiry), client, null, 200).path("terms").path("eventDate").asText())
                .isEqualTo(date.toString());
    }

    @Test
    void aNewerDateChangeReplacesAnUnsignedUpdateAndReturningToSignedTermsNeedsNoSignature() throws Exception {
        long event = venueOnlyEvent();
        long inquiry = events.findById(event).orElseThrow().getInquiry().getId();
        String path = agreementPath(inquiry) + "/amendments";
        call(PUT, "/events/" + event + "/date?newDate=" + date.plusDays(7), coordinator, null, 200);
        JsonNode first = call(GET, path, client, null, 200).get(0);
        call(PUT, "/events/" + event + "/date?newDate=" + date.plusDays(14), coordinator, null, 200);

        JsonNode both = call(GET, path, client, null, 200);
        assertThat(both).hasSize(2);
        assertThat(both.get(0).path("state").asText()).isEqualTo("SUPERSEDED");
        assertThat(both.get(1).path("state").asText()).isEqualTo("AWAITING_SIGNATURES");
        JsonNode stale = call(POST, path + "/" + first.path("id").asLong() + "/signature", client,
                Map.of("name", "Client", "revision", first.path("revision").asText(), "consent", true), 400);
        assertThat(stale.path("code").asText()).isEqualTo("AGREEMENT_AMENDMENT_INVALID");

        call(PUT, "/events/" + event + "/date?newDate=" + date, coordinator, null, 200);
        JsonNode returned = call(GET, path, client, null, 200);
        assertThat(returned).hasSize(2);
        assertThat(nodes(returned)).allSatisfy(item -> assertThat(item.path("state").asText()).isEqualTo("SUPERSEDED"));
    }

    @Test
    void movingABookedEventToAnotherVenueAlsoRequiresNewSignatures() throws Exception {
        long event = venueOnlyEvent();
        long inquiry = events.findById(event).orElseThrow().getInquiry().getId();
        Venue other = venues.save(Venue.builder().name("Second Hall " + run).capacity(300)
                .setupBufferDays(1).teardownBufferDays(1).active(true).build());
        call(PUT, "/events/" + event, coordinator, Map.of("venueId", other.getId(), "venue", other.getName()), 200);
        JsonNode update = call(GET, agreementPath(inquiry) + "/amendments", client, null, 200).get(0);
        assertThat(update.path("changeType").asText()).isEqualTo("VENUE");
        assertThat(update.path("previousTerms").path("venue").asText()).isEqualTo(venue.getName());
        assertThat(update.path("terms").path("venue").asText()).isEqualTo(other.getName());
    }

    private long venueOnlyEvent() throws Exception {
        long inquiry = submittedInquiry();
        var venueOnly = new java.util.HashMap<>(proposal());
        venueOnly.put("categories", List.of());
        call(POST, "/inquiries/" + inquiry + "/proposal", coordinator, venueOnly, 200);
        call(PATCH, "/inquiries/" + inquiry + "/accept", client, Map.of(), 200);
        return convert(inquiry, 200).path("id").asLong();
    }

    private void finishTasks(long event) throws Exception {
        for (JsonNode task : nodes(checklist(event))) {
            if (!task.path("isComplete").asBoolean()) {
                call(PATCH, "/checklists/" + task.path("id").asLong() + "/complete", coordinator, null, 200);
            }
        }
    }

    @Test
    void intentionallyEmptyProposalDoesNotRestoreRequestedServicesInTheContractOrBooking() throws Exception {
        assertEmptyContractAndBooking(submittedInquiry());
    }

    @Test
    void intentionallyEmptyInquiryDoesNotAddDefaultServicesAtSigningOrBooking() throws Exception {
        long inquiry = call(POST, "/inquiries", client, Map.of("clientId", client.getId(),
                "clientName", client.getFullName(), "eventType", "conference", "eventDate", date.toString(),
                "expectedAttendees", 150, "requestedCategories", List.of()), 201).path("id").asLong();
        assertEmptyContractAndBooking(inquiry);
    }

    private void assertEmptyContractAndBooking(long inquiry) throws Exception {
        var emptyProposal = new java.util.HashMap<>(proposal());
        emptyProposal.put("categories", List.of());
        call(POST, "/inquiries/" + inquiry + "/proposal", coordinator, emptyProposal, 200);
        call(PATCH, "/inquiries/" + inquiry + "/accept", client, Map.of(), 200);
        JsonNode services = call(GET, agreementPath(inquiry), client, null, 200).path("terms").path("services");
        assertThat(services.isArray()).isTrue();
        assertThat(services).isEmpty();
        long event = convert(inquiry, 200).path("id").asLong();
        assertThat(nodes(offers(event))).isEmpty();
        assertThat(events.findById(event).orElseThrow().getRequiredCategories()).isEqualTo("[]");
    }

    @Test
    void emptySelectionsStayEmptyUntilTheClientSelectsServices() throws Exception {
        vendor("Fallback AV", "av", 4.0, date.plusYears(1));
        JsonNode inquiry = call(POST, "/inquiries", client, Map.of(
                "clientId", client.getId(), "clientName", client.getFullName(), "eventType", "conference",
                "eventDate", date.toString(), "expectedAttendees", 150, "requestedCategories", List.of()), 201);
        assertThat(inquiry.path("requestedCategories").isArray()).isTrue();
        assertThat(nodes(inquiry.path("requestedCategories"))).isEmpty();

        String path = "/inquiries/" + inquiry.path("id").asLong();
        var proposalWithEmptySelection = new java.util.HashMap<>(proposal());
        proposalWithEmptySelection.put("categories", List.of());
        JsonNode sent = call(POST, path + "/proposal", coordinator, proposalWithEmptySelection, 200);
        assertThat(sent.path("proposal").path("categories")).isEqualTo(inquiry.path("requestedCategories"));

        call(PATCH, path + "/accept", client, Map.of("categories", List.of("av")), 200);
        JsonNode converted = convert(inquiry.path("id").asLong(), 200);
        assertThat(nodes(offers(converted.path("id").asLong())).stream()
                .map(offer -> offer.path("serviceCategory").asText())).containsExactly("av");
    }

    @Test
    void vendorIssuesRequireCoordinatorVerificationAndKeepProgressHistory() throws Exception {
        VendorActor supplier = vendor("Issue AV", "av", 4.0, date.plusYears(1));
        VendorActor otherSupplier = vendor("Issue Security", "security", 4.0, date.plusYears(1));
        long event = convert(acceptedInquiry(), 200).path("id").asLong();
        JsonNode offer = currentOffer(event, "av");
        respond(offer, supplier.user(), "ACCEPTED");
        String path = "/events/" + event + "/issues";
        var report = Map.of("title", "Replacement projector needed", "description", "The projector is unavailable",
                "priority", "HIGH", "assignmentId", offer.path("id").asLong());
        call(POST, path, client, report, 403);
        User outsider = user("other-issue-vendor", Role.VENDOR);
        call(POST, path, outsider, report, 403);
        JsonNode issue = call(POST, path, supplier.user(), report, 201);
        assertNotice(coordinator, "Event issue reported", "/coordinator/events/" + event);
        String issuePath = "/issues/" + issue.path("id").asLong();
        assertThat(issue.path("status").asText()).isEqualTo("OPEN");
        assertThat(issue.path("responsible").path("role").asText()).isEqualTo("COORDINATOR");
        assertThat(nodes(call(GET, path, supplier.user(), null, 200))).hasSize(1);
        assertThat(nodes(call(GET, path, otherSupplier.user(), null, 200))).isEmpty();
        call(POST, issuePath + "/updates", otherSupplier.user(), Map.of("note", "Another supplier's update"), 403);
        call(POST, issuePath + "/updates", outsider, Map.of("note", "Unrelated update"), 403);

        var edit = new java.util.HashMap<String, Object>();
        edit.put("version", issue.path("version").asLong());
        edit.put("priority", "URGENT");
        edit.put("responsibleUserId", supplier.user().getId());
        edit.put("dueDate", LocalDate.now().minusDays(1).toString());
        edit.put("status", "RESOLVED");
        edit.put("resolutionNote", "Replacement verified");
        call(PUT, issuePath, supplier.user(), edit, 403);
        call(PUT, issuePath, coordinator, edit, 400);
        edit.put("status", "IN_PROGRESS");
        JsonNode assigned = call(PUT, issuePath, coordinator, edit, 200);
        assertNotice(supplier.user(), "An event issue needs your attention",
                "/vendor/assignments/" + offer.path("id").asLong());
        assertThat(assigned.path("overdue").asBoolean()).isTrue();
        assertThat(assigned.path("responsible").path("id").asLong()).isEqualTo(supplier.user().getId());
        assertThat(nodes(call(GET, "/issues", coordinator, null, 200)))
                .anySatisfy(item -> assertThat(item.path("id").asLong()).isEqualTo(issue.path("id").asLong()));
        call(PUT, issuePath, coordinator, edit, 400); // A stale form cannot overwrite a coordinator decision.
        call(POST, issuePath + "/updates", supplier.user(), Map.of("note", "Replacement delivered"), 200);
        edit.put("version", assigned.path("version").asLong());
        edit.put("status", "RESOLVED");
        edit.put("resolutionNote", " ");
        call(PUT, issuePath, coordinator, edit, 400);
        edit.put("resolutionNote", "Replacement tested and verified");
        JsonNode resolved = call(PUT, issuePath, coordinator, edit, 200);
        assertNotice(supplier.user(), "Event issue resolved", "/vendor/assignments/" + offer.path("id").asLong());
        assertThat(nodes(call(GET, "/notifications", supplier.user(), null, 200).path("items")))
                .filteredOn(item -> item.path("title").asText().equals("Event issue resolved")).hasSize(1);
        assertThat(resolved.path("resolvedBy").path("id").asLong()).isEqualTo(coordinator.getId());
        assertThat(resolved.path("overdue").asBoolean()).isFalse();
        JsonNode persisted = nodes(call(GET, path, supplier.user(), null, 200)).get(0);
        assertThat(persisted.path("resolutionNote").asText()).isEqualTo("Replacement tested and verified");
        assertThat(nodes(persisted.path("updates"))).hasSize(4);
        call(POST, issuePath + "/updates", supplier.user(), Map.of("note", "Late edit"), 400);
        assertThat(nodes(call(GET, "/issues", coordinator, null, 200)))
                .noneSatisfy(item -> assertThat(item.path("id").asLong()).isEqualTo(issue.path("id").asLong()));
    }

    @Test
    void issueLinksCannotPointToAnotherEventAndTaskRemovalPreservesTheIssue() throws Exception {
        User admin = user("issue-admin", Role.ADMIN);
        vendor("Linked AV", "av", 4.0, date.plusYears(1));
        long firstEvent = convert(acceptedInquiry(), 200).path("id").asLong();
        vendor("Other event AV", "av", 4.0, date.plusYears(1));
        venue = venues.save(Venue.builder().name("Second issue hall " + run).capacity(300).active(true).build());
        long secondEvent = convert(acceptedInquiry(), 200).path("id").asLong();
        long otherAssignment = currentOffer(secondEvent, "av").path("id").asLong();
        long otherTask = nodes(checklist(secondEvent)).get(0).path("id").asLong();
        String path = "/events/" + firstEvent + "/issues";
        var report = new java.util.HashMap<String, Object>();
        report.put("title", "Preparation problem");
        report.put("description", "Task needs coordinator review");
        report.put("priority", "MEDIUM");
        report.put("assignmentId", otherAssignment);
        call(POST, path, coordinator, report, 400);
        report.remove("assignmentId");
        report.put("checklistId", otherTask);
        call(POST, path, coordinator, report, 400);
        JsonNode manualTask = call(POST, "/checklists", coordinator,
                Map.of("eventId", firstEvent, "itemName", "Temporary issue task", "ownerRole", "COORDINATOR"), 201);
        report.put("checklistId", manualTask.path("id").asLong());
        JsonNode issue = call(POST, path, coordinator, report, 201);
        http.perform(MockMvcRequestBuilders.delete("/api/v1/checklists/{id}", manualTask.path("id").asLong())
                        .header("Authorization", "Bearer " + jwt.generateJwtToken(admin.getUsername(), admin.getRole().name())))
                .andExpect(status().isNoContent());
        JsonNode persisted = nodes(call(GET, path, coordinator, null, 200)).get(0);
        assertThat(persisted.path("id").asLong()).isEqualTo(issue.path("id").asLong());
        assertThat(persisted.path("checklistId").isNull()).isTrue();
        call(PATCH, "/events/" + firstEvent + "/status?status=CANCELLED", coordinator, null, 200);
        call(POST, path, coordinator, report, 400);
    }

    @Test
    void coordinatorOwnershipFollowsConversionAndRoutesIssuesThroughAnAuditedHandover() throws Exception {
        User admin = user("ownership-admin", Role.ADMIN);
        User replacement = user("replacement-coordinator", Role.COORDINATOR);
        VendorActor supplier = vendor("Ownership AV", "av", 4.0, date.plusYears(1));
        long inquiry = submittedInquiry();
        String ownerPath = "/inquiries/" + inquiry + "/coordinator";
        call(POST, ownerPath + "/claim", client, null, 403);
        call(POST, ownerPath + "/claim", admin, null, 403);
        call(POST, ownerPath + "/claim", supplier.user(), null, 403);
        JsonNode claimed = call(POST, ownerPath + "/claim", coordinator, null, 200);
        assertThat(claimed.path("coordinator").path("id").asLong()).isEqualTo(coordinator.getId());
        call(POST, ownerPath + "/claim", replacement, null, 409);
        assertThat(nodes(call(POST, ownerPath + "/claim", coordinator, null, 200).path("history"))).hasSize(1);

        var handover = new java.util.HashMap<String, Object>();
        handover.put("coordinatorId", replacement.getId());
        handover.put("expectedVersion", claimed.path("version").asLong());
        handover.put("reason", "Balance the preparation workload");
        call(PUT, ownerPath, coordinator, handover, 403);
        handover.put("coordinatorId", client.getId());
        call(PUT, ownerPath, admin, handover, 400);
        replacement.setActive(false);
        users.saveAndFlush(replacement);
        handover.put("coordinatorId", replacement.getId());
        call(PUT, ownerPath, admin, handover, 400);
        replacement.setActive(true);
        users.saveAndFlush(replacement);
        JsonNode reassigned = call(PUT, ownerPath, admin, handover, 200);
        assertNotice(replacement, "Work assigned to you", "/coordinator/inquiries/" + inquiry);
        assertNotice(client, "Your coordinator changed", "/client/inquiries/" + inquiry);
        call(PUT, ownerPath, admin, handover, 409);
        call(GET, "/inquiries/" + inquiry, coordinator, null, 200);
        call(PUT, "/inquiries/" + inquiry, coordinator, Map.of("requirements", "Unauthorized change"), 409);
        call(PUT, "/inquiries/" + inquiry, replacement, Map.of("requirements", "Reviewed requirements"), 200);
        call(POST, "/inquiries/" + inquiry + "/proposal", coordinator, proposal(), 409);
        call(POST, "/inquiries/" + inquiry + "/proposal", replacement, proposal(), 200);
        call(PUT, "/inquiries/" + inquiry + "/proposal", coordinator, proposal(), 409);
        call(PATCH, "/inquiries/" + inquiry + "/accept", client, null, 200);
        String receipt = signAndUpload(inquiry, replacement);
        long event = call(POST, agreementPath(inquiry) + "/receipt/verify", replacement,
                Map.of("receiptUploadedAt", receipt), 200).path("id").asLong();
        call(GET, "/events/" + event, coordinator, null, 200);
        call(PUT, "/events/" + event + "/date?newDate=" + date.plusDays(5), coordinator, null, 409);
        call(POST, "/checklists/event/" + event + "/generate", coordinator, null, 409);
        call(POST, "/assignments/event/" + event + "/auto", coordinator, null, 409);
        assertThat(call(GET, "/events/" + event, client, null, 200).path("coordinator").path("id").asLong())
                .isEqualTo(replacement.getId());
        assertThat(call(GET, "/inquiries/" + inquiry, client, null, 200).path("coordinator").path("id").asLong())
                .isEqualTo(replacement.getId());
        JsonNode offer = currentOffer(event, "av");
        respond(offer, supplier.user(), "ACCEPTED");
        JsonNode issue = call(POST, "/events/" + event + "/issues", supplier.user(),
                Map.of("title", "Projector problem", "description", "Need a replacement", "priority", "HIGH",
                        "assignmentId", offer.path("id").asLong()), 201);
        assertThat(issue.path("responsible").path("id").asLong()).isEqualTo(replacement.getId());
        handover.put("coordinatorId", coordinator.getId());
        handover.put("expectedVersion", reassigned.path("version").asLong());
        handover.put("reason", "Lead coordinator returned");
        JsonNode finalOwner = call(PUT, ownerPath, admin, handover, 200);
        assertNotice(coordinator, "Work assigned to you", "/coordinator/events/" + event);
        assertNotice(replacement, "Work handed to another coordinator", "/coordinator/events/" + event);
        assertNotice(client, "Your coordinator changed", "/client/events/" + event);
        call(POST, "/checklists/event/" + event + "/generate", replacement, null, 409);
        call(POST, "/checklists/event/" + event + "/generate", coordinator, null, 200);
        assertThat(nodes(finalOwner.path("history"))).hasSize(3);
        assertThat(finalOwner.path("history").get(0).path("changedById").asLong()).isEqualTo(admin.getId());
        JsonNode transferred = nodes(call(GET, "/events/" + event + "/issues", coordinator, null, 200)).get(0);
        assertThat(transferred.path("responsible").path("id").asLong()).isEqualTo(coordinator.getId());
        assertThat(transferred.path("updates").get(1).path("note").asText()).contains("Coordinator handover");
        JsonNode workload = nodes(call(GET, "/coordinators/workload", coordinator, null, 200)).stream()
                .filter(item -> item.path("coordinator").path("id").asLong() == coordinator.getId()).findFirst().orElseThrow();
        assertThat(workload.path("events").asLong()).isEqualTo(1);
        assertThat(workload.path("inquiries").asLong()).isZero();
        call(GET, ownerPath, client, null, 403);
        assertThat(call(GET, "/events/" + event, client, null, 200).path("coordinator").has("passwordHash")).isFalse();
    }

    @Test
    void competingCoordinatorClaimsHaveOneOwnerAndOneHistoryEntry() throws Exception {
        long inquiry = submittedInquiry();
        User competitor = user("competing-coordinator", Role.COORDINATOR);
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            java.util.List<Future<Integer>> responses = new java.util.ArrayList<>();
            for (User actor : List.of(coordinator, competitor)) {
                responses.add(executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return http.perform(MockMvcRequestBuilders.post("/api/v1/inquiries/{id}/coordinator/claim", inquiry)
                                    .header("Authorization", "Bearer " + jwt.generateJwtToken(actor.getUsername(), actor.getRole().name())))
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            assertThat(List.of(responses.get(0).get(20, TimeUnit.SECONDS), responses.get(1).get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
            JsonNode ownership = call(GET, "/inquiries/" + inquiry + "/coordinator", coordinator, null, 200);
            assertThat(nodes(ownership.path("history"))).hasSize(1);
            assertThat(ownership.path("version").asLong()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void legacyUnassignedEventsCanReceiveALeadWithoutMovingVendorWorkOrResolvedIssues() throws Exception {
        User admin = user("legacy-owner-admin", Role.ADMIN);
        User lead = user("legacy-event-lead", Role.COORDINATOR);
        VendorActor supplier = vendor("Legacy AV", "av", 4.0, date.plusYears(1));
        long inquiry = acceptedInquiry();
        jdbc.update("DELETE FROM coordinator_assignment_history WHERE inquiry_id = ?", inquiry);
        jdbc.update("UPDATE inquiries SET coordinator_id = NULL, coordinator_version = 0 WHERE id = ?", inquiry);
        // Create a historical fixture that predates contract and receipt verification.
        var legacyRequest = new com.aicc.eventmanagement.payload.ConvertToEventRequest();
        legacyRequest.setName("Legacy unassigned event");
        long event = inquiryService.convertToEvent(inquiry, legacyRequest).getId();
        JsonNode offer = currentOffer(event, "av");
        respond(offer, supplier.user(), "ACCEPTED");
        String issuePath = "/events/" + event + "/issues";
        var report = new java.util.HashMap<String, Object>();
        report.put("title", "Legacy preparation problem");
        report.put("description", "Requires coordinator review");
        report.put("priority", "MEDIUM");
        report.put("assignmentId", offer.path("id").asLong());
        assertThat(call(POST, issuePath, supplier.user(), report, 400).path("code").asText()).isEqualTo("NO_COORDINATOR");
        long coordinatorIssue = call(POST, issuePath, coordinator, report, 201).path("id").asLong();
        report.put("responsibleUserId", supplier.user().getId());
        long vendorIssue = call(POST, issuePath, coordinator, report, 201).path("id").asLong();
        report.remove("responsibleUserId");
        JsonNode resolvedIssue = call(POST, issuePath, coordinator, report, 201);
        var edit = new java.util.HashMap<String, Object>();
        edit.put("version", resolvedIssue.path("version").asLong());
        edit.put("priority", "MEDIUM");
        edit.put("responsibleUserId", coordinator.getId());
        edit.put("status", "IN_PROGRESS");
        resolvedIssue = call(PUT, "/issues/" + resolvedIssue.path("id").asLong(), coordinator, edit, 200);
        edit.put("version", resolvedIssue.path("version").asLong());
        edit.put("status", "RESOLVED");
        edit.put("resolutionNote", "Verified before the handover");
        resolvedIssue = call(PUT, "/issues/" + resolvedIssue.path("id").asLong(), coordinator, edit, 200);
        String ownerPath = "/inquiries/" + inquiry + "/coordinator";
        call(PUT, ownerPath, admin, Map.of("coordinatorId", lead.getId(), "expectedVersion", 0,
                "reason", "Assign a lead to existing work"), 200);
        for (JsonNode issue : nodes(call(GET, issuePath, coordinator, null, 200))) {
            long expected = issue.path("id").asLong() == coordinatorIssue ? lead.getId()
                    : issue.path("id").asLong() == vendorIssue ? supplier.user().getId() : coordinator.getId();
            assertThat(issue.path("responsible").path("id").asLong()).isEqualTo(expected);
        }
        assertThat(call(POST, issuePath, supplier.user(), report, 201).path("responsible").path("id").asLong())
                .isEqualTo(lead.getId());
        call(PATCH, "/events/" + event + "/status?status=CANCELLED", coordinator, null, 409);
        call(PATCH, "/events/" + event + "/status?status=CANCELLED", lead, null, 200);
        call(PUT, ownerPath, admin, Map.of("coordinatorId", coordinator.getId(), "expectedVersion", 1,
                "reason", "Attempt to move closed work"), 400);
    }

    @Test
    void firstProposalPicksUpUnclaimedInquiryAndConversionKeepsThatHandler() throws Exception {
        long inquiry = submittedInquiry();
        String path = "/inquiries/" + inquiry;
        User converter = user("converting-coordinator", Role.COORDINATOR);
        call(GET, path, converter, null, 200);
        assertThat(call(GET, path + "/coordinator", coordinator, null, 200).path("coordinator").isNull()).isTrue();
        JsonNode sent = call(POST, path + "/proposal", coordinator, proposal(), 200);
        assertThat(sent.path("coordinator").path("id").asLong()).isEqualTo(coordinator.getId());
        call(PATCH, path + "/accept", client, null, 200);
        call(GET, path + "/booking-agreement", converter, null, 403);
        JsonNode event = convert(inquiry, 200);
        assertThat(event.path("coordinator").path("id").asLong()).isEqualTo(coordinator.getId());
        assertThat(nodes(call(GET, path + "/coordinator", coordinator, null, 200).path("history"))).hasSize(1);
    }

    @Test
    void clientCalendarShowsCapacityBlackoutsAndBookingBuffersWithoutBookingDetails() throws Exception {
        // This scenario needs exactly one eligible hall; MySQL migrations also seed
        // larger brochure venues, which correctly keep the aggregate calendar available.
        jdbc.update("UPDATE venues SET is_active = false WHERE id <> ?", venue.getId());
        venue.setCapacity(900);
        venues.saveAndFlush(venue);
        User admin = user("calendar-admin", Role.ADMIN);
        call(POST, "/venues/" + venue.getId() + "/unavailable-dates", admin,
                Map.of("date", date.minusDays(5).toString(), "reason", "Private maintenance note"), 201);
        convert(acceptedInquiry(), 200);

        String calendar = "/venues/availability/calendar?start=" + date.minusDays(4)
                + "&end=" + date.minusDays(2);
        List<JsonNode> days = nodes(call(GET, calendar + "&attendees=850", client, null, 200));
        assertThat(days).hasSize(3);
        assertThat(days.stream().map(day -> day.path("available").asBoolean()))
                .containsExactly(false, true, false);
        assertThat(days).allSatisfy(day -> {
            assertThat(day.size()).isEqualTo(3);
            assertThat(day.hasNonNull("date")).isTrue();
            assertThat(day.path("held").asBoolean()).isFalse();
        });
        assertThat(nodes(call(GET, calendar + "&attendees=901", client, null, 200)))
                .allSatisfy(day -> assertThat(day.path("available").asBoolean()).isFalse());
        for (var expected : Map.of(date.minusDays(4), "administrator-blocked",
                date.minusDays(2), "confirmed venue booking").entrySet()) {
            JsonNode fit = nodes(call(GET, "/venues/availability/reasons?date=" + expected.getKey()
                    + "&attendees=901", client, null, 200)).stream()
                    .filter(row -> row.path("venueId").asLong() == venue.getId()).findFirst().orElseThrow();
            assertThat(fit.path("available").asBoolean()).isFalse();
            assertThat(fit.path("reasons").toString()).contains("Capacity 900 is below 901", expected.getValue())
                    .doesNotContain("Private maintenance note");
        }
        call(GET, "/venues/availability/calendar?start=" + date + "&end=" + date.plusDays(31), client, null, 400);

        venues.saveAndFlush(Venue.builder().name("Open calendar hall " + run).capacity(900).active(true).build());
        String bookingDay = "/venues/availability/calendar?start=" + date + "&end=" + date;
        assertThat(call(GET, bookingDay, client, null, 200).get(0).path("available").asBoolean()).isTrue();
        assertThat(call(GET, bookingDay + "&venueId=" + venue.getId(), client, null, 200)
                .get(0).path("available").asBoolean()).isFalse();
    }

    private long submittedInquiry() throws Exception {
        return call(POST, "/inquiries", client, Map.of("clientId", client.getId(), "clientName", client.getFullName(),
                "eventType", "conference", "eventDate", date.toString(), "endDate", date.plusDays(1).toString(),
                "expectedAttendees", 150, "requirements", "AV equipment, security and in-house catering",
                "requestedCategories", List.of("av", "security", "catering")), 201).path("id").asLong();
    }

    @Test
    void bookingAlternativesRespectSeatingFullWindowsAndExplicitDateFlexibility() throws Exception {
        jdbc.update("UPDATE venues SET is_active = false WHERE id <> ?", venue.getId());
        venue.setLayoutCapacities("{\"THEATRE\":300,\"CLASSROOM\":100}"); venues.saveAndFlush(venue);
        User admin = user("options-admin", Role.ADMIN);
        call(POST, "/venues/" + venue.getId() + "/unavailable-dates", admin,
                Map.of("date", date.minusDays(1).toString(), "reason", "Maintenance on setup day"), 201);
        var request = new java.util.HashMap<String,Object>();
        request.put("date", date.toString()); request.put("attendees", 200);
        request.put("eventType", "meeting"); request.put("tableSetup", "CLASSROOM"); request.put("flexibleDays", 3);
        long bookingCount = bookings.count(), eventCount = events.count();
        assertThat(call(POST, "/booking-options", client, request, 200).path("options")).isEmpty();
        request.put("tableSetup", "THEATRE"); request.put("flexibleDays", 0);
        assertThat(call(POST, "/booking-options", client, request, 200).path("options")).isEmpty();
        request.put("flexibleDays", 3);
        JsonNode result = call(POST, "/booking-options", client, request, 200);
        assertThat(nodes(result.path("options"))).isNotEmpty().allSatisfy(option -> {
            LocalDate start = LocalDate.parse(option.path("eventDate").asText());
            assertThat(Math.abs(option.path("daysShift").asInt())).isBetween(1, 3);
            assertThat(option.path("bookedFrom").asText()).isEqualTo(start.minusDays(1).toString());
            assertThat(option.path("bookedThrough").asText()).isEqualTo(start.plusDays(1).toString());
        });
        request.put("eventType", "exhibition"); request.put("date", date.plusDays(10).toString()); request.put("flexibleDays", 0);
        JsonNode exhibition = call(POST, "/booking-options", coordinator, request, 200).path("options").get(0);
        assertThat(java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(exhibition.path("bookedFrom").asText()),
                LocalDate.parse(exhibition.path("bookedThrough").asText())) + 1).isGreaterThanOrEqualTo(7);
        assertThat(bookings.count()).isEqualTo(bookingCount); assertThat(events.count()).isEqualTo(eventCount);
        request.put("flexibleDays", 15); call(POST, "/booking-options", client, request, 400);
        request.put("flexibleDays", 0); request.put("inquiryId", submittedInquiry());
        call(POST, "/booking-options", client, request, 403);
    }

    @Test
    void waitingListDetectsReleasedDatesNotifiesBothPartiesOnceAndCreatesNoBooking() throws Exception {
        jdbc.update("UPDATE venues SET is_active = false WHERE id <> ?", venue.getId());
        long inquiry = proposedInquiry();
        User admin = user("watch-admin", Role.ADMIN);
        JsonNode block = call(POST, "/venues/" + venue.getId() + "/unavailable-dates", admin,
                Map.of("date", date.toString(), "reason", "Unavailable for this request"), 201);
        String path = "/inquiries/" + inquiry + "/availability-watch";
        call(POST, path, coordinator, null, 403);
        call(POST, path, user("other-watcher", Role.CLIENT), null, 404);
        assertThat(call(POST, path, client, null, 200).path("status").asText()).isEqualTo("WAITING");
        call(POST, path, client, null, 200);
        var watch = watchRecords.findByInquiryId(inquiry).orElseThrow();
        availabilityWatches.process(watch.getId(), java.time.Instant.now());
        assertThat(call(GET, path, client, null, 200).path("status").asText()).isEqualTo("WAITING");
        call(org.springframework.http.HttpMethod.DELETE, "/venues/" + venue.getId() + "/unavailable-dates/" + block.path("id").asLong(), admin, null, 204);
        long bookingCount = bookings.count();
        var parallelChecks = Executors.newFixedThreadPool(2);
        CountDownLatch startChecks = new CountDownLatch(1);
        try {
            var first = parallelChecks.submit(() -> { startChecks.await(); availabilityWatches.process(watch.getId(), java.time.Instant.now()); return true; });
            var second = parallelChecks.submit(() -> { startChecks.await(); availabilityWatches.process(watch.getId(), java.time.Instant.now()); return true; });
            startChecks.countDown(); first.get(15, TimeUnit.SECONDS); second.get(15, TimeUnit.SECONDS);
        } finally { parallelChecks.shutdownNow(); }
        availabilityWatches.process(watch.getId(), java.time.Instant.now().plusSeconds(60));
        assertThat(call(GET, path, client, null, 200).path("status").asText()).isEqualTo("NOTIFIED");
        assertNotice(client, "A suitable venue became available", "/client/inquiries/" + inquiry);
        assertNotice(coordinator, "A waiting-list inquiry has a venue option", "/coordinator/inquiries/" + inquiry);
        assertThat(nodes(call(GET, "/notifications", client, null, 200).path("items")))
                .filteredOn(item -> item.path("title").asText().equals("A suitable venue became available")).hasSize(1);
        assertThat(bookings.count()).isEqualTo(bookingCount);
        assertThat(events.findByInquiryId(inquiry)).isEmpty();
        assertThat(inquiries.findById(inquiry).orElseThrow().getStatus()).isEqualTo(EventStatus.PROPOSAL_SENT);
    }

    @Test
    void waitingListStopsOnOptOutAndRecognizesAnExpiredHold() throws Exception {
        jdbc.update("UPDATE venues SET is_active = false WHERE id <> ?", venue.getId());
        User admin = user("watch-hold-admin", Role.ADMIN);
        long inquiry = submittedInquiry();
        String path = "/inquiries/" + inquiry + "/availability-watch";
        call(POST, path, client, null, 400); // No reason to wait while a room fits now.
        call(POST, "/venues/" + venue.getId() + "/hold", coordinator,
                Map.of("startDate", date.minusDays(1).toString(), "days", 4), 201);
        call(POST, path, client, null, 200);
        long watch = watchRecords.findByInquiryId(inquiry).orElseThrow().getId();
        call(org.springframework.http.HttpMethod.DELETE, path, client, null, 200);
        availabilityWatches.process(watch, java.time.Instant.now());
        assertThat(call(GET, path, client, null, 200).path("status").asText()).isEqualTo("CANCELLED");
        call(POST, path, client, null, 200);
        var holds = bookings.findByVenueId(venue.getId());
        holds.forEach(row -> row.setExpiresAt(java.time.LocalDateTime.now().minusSeconds(1))); bookings.saveAllAndFlush(holds);
        availabilityWatches.process(watch, java.time.Instant.now());
        assertThat(call(GET, path, client, null, 200).path("status").asText()).isEqualTo("NOTIFIED");
    }

    @Test
    void clientSignupRejectsBlankMalformedAndOversizedEmailAddresses() throws Exception {
        String username = "signup-" + run;
        for (String email : List.of(" ", "not-an-email", "a".repeat(90) + "@example.test")) {
            JsonNode invalid = publicPost("/api/auth/register", Map.of("username", username, "email", email,
                    "password", "Fixture-only-password", "fullName", "AICC test client", "role", "CLIENT"), 400);
            assertThat(invalid.path("details").path("email").asText()).isNotBlank();
        }
        assertThat(users.existsByUsername(username)).isFalse();
        String email = username + "@example.test";
        http.perform(MockMvcRequestBuilders.post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("username", username, "email", " " + email + " ",
                        "password", "Fixture-only-password", "fullName", "AICC test client", "role", "CLIENT"))))
                .andExpect(status().isOk());
        assertThat(users.findByUsername(username).orElseThrow().getEmail()).isEqualTo(email);
    }

    @Test
    void passwordResetIsPrivateSingleUseAndEndsExistingSessions() throws Exception {
        String oldJwt = jwt.generateJwtToken(client.getUsername(), "CLIENT");
        JsonNode unknown = publicPost("/api/auth/forgot-password", Map.of("email", "missing-" + run + "@example.test"), 202);
        JsonNode known = publicPost("/api/auth/forgot-password", Map.of("email", client.getEmail()), 202);
        assertThat(known).isEqualTo(unknown);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000)).sendWorkflowNotification(
                org.mockito.ArgumentMatchers.argThat(notice -> notice.recipient().equals(client.getEmail())
                        && notice.title().equals("Reset your AICC password") && notice.accountSecurity()));
        var captured = org.mockito.ArgumentCaptor.forClass(com.aicc.eventmanagement.services.NotificationService.EmailRequested.class);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000).atLeastOnce()).sendWorkflowNotification(captured.capture());
        String link = captured.getAllValues().stream().filter(notice -> notice.recipient().equals(client.getEmail())
                && notice.title().equals("Reset your AICC password")).findFirst().orElseThrow().path();
        String token = link.substring(link.indexOf("#token=") + 7);
        assertThat(recoveryRecords.findById(client.getId()).orElseThrow().getTokenHash()).isNotEqualTo(token).hasSize(64);
        String newPassword = "New demo password 2027!";
        publicPost("/api/auth/reset-password", Map.of("token", token, "password", newPassword), 200);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000)).sendWorkflowNotification(
                org.mockito.ArgumentMatchers.argThat(notice -> notice.recipient().equals(client.getEmail())
                        && notice.title().equals("Your AICC password changed") && notice.accountSecurity()));
        publicPost("/api/auth/reset-password", Map.of("token", token, "password", newPassword), 400);
        assertThat(recoveryRecords.findById(client.getId())).isEmpty();
        http.perform(MockMvcRequestBuilders.get("/api/v1/users/me").header("Authorization", "Bearer " + oldJwt)).andExpect(status().isForbidden());
        JsonNode login = publicPost("/api/auth/login", Map.of("username", client.getUsername(), "password", newPassword), 200);
        http.perform(MockMvcRequestBuilders.get("/api/v1/users/me").header("Authorization", "Bearer " + login.path("accessToken").asText())).andExpect(status().isOk());
        assertThat(passwordEncoder.matches(newPassword, users.findById(client.getId()).orElseThrow().getPasswordHash())).isTrue();
    }

    @Test
    void expiredPasswordResetLinksCannotChangeTheAccount() throws Exception {
        publicPost("/api/auth/forgot-password", Map.of("email", client.getEmail()), 202);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000)).sendWorkflowNotification(
                org.mockito.ArgumentMatchers.argThat(notice -> notice.recipient().equals(client.getEmail()) && notice.title().equals("Reset your AICC password")));
        var captured = org.mockito.ArgumentCaptor.forClass(com.aicc.eventmanagement.services.NotificationService.EmailRequested.class);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000).atLeastOnce()).sendWorkflowNotification(captured.capture());
        String link = captured.getAllValues().stream().filter(notice -> notice.recipient().equals(client.getEmail())
                && notice.title().equals("Reset your AICC password")).findFirst().orElseThrow().path();
        var recovery = recoveryRecords.findById(client.getId()).orElseThrow();
        recovery.setExpiresAt(java.time.Instant.now().minusSeconds(1)); recoveryRecords.saveAndFlush(recovery);
        String before = users.findById(client.getId()).orElseThrow().getPasswordHash();
        publicPost("/api/auth/reset-password", Map.of("token", link.substring(link.indexOf("#token=")+7), "password", "Another demo password!"), 400);
        assertThat(users.findById(client.getId()).orElseThrow().getPasswordHash()).isEqualTo(before);
    }

    private JsonNode publicPost(String path, Object body, int expected) throws Exception {
        MvcResult result = http.perform(MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body))).andExpect(status().is(expected)).andReturn();
        return json.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void simultaneousPasswordResetsConsumeTheLinkOnlyOnce() throws Exception {
        publicPost("/api/auth/forgot-password", Map.of("email", client.getEmail()), 202);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000)).sendWorkflowNotification(
                org.mockito.ArgumentMatchers.argThat(notice -> notice.recipient().equals(client.getEmail()) && notice.title().equals("Reset your AICC password")));
        var captured = org.mockito.ArgumentCaptor.forClass(com.aicc.eventmanagement.services.NotificationService.EmailRequested.class);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.atLeastOnce()).sendWorkflowNotification(captured.capture());
        String link = captured.getAllValues().stream().filter(notice -> notice.recipient().equals(client.getEmail())
                && notice.title().equals("Reset your AICC password")).findFirst().orElseThrow().path();
        String token = link.substring(link.indexOf("#token=") + 7);
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            java.util.concurrent.Callable<Integer> reset = () -> {
                start.await(10, TimeUnit.SECONDS);
                return http.perform(MockMvcRequestBuilders.post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("token", token, "password", "A new concurrent password!"))))
                        .andReturn().getResponse().getStatus();
            };
            var first = executor.submit(reset); var second = executor.submit(reset); start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 400);
            assertThat(users.findById(client.getId()).orElseThrow().getTokenVersion()).isEqualTo(1);
        } finally { executor.shutdownNow(); }
    }

    private long proposedInquiry() throws Exception {
        long inquiry = submittedInquiry();
        JsonNode submittedTimeline = call(GET, "/inquiries/" + inquiry + "/timeline", client, null, 200);
        assertThat(submittedTimeline.path("proposalSent").asBoolean()).isFalse();
        assertThat(submittedTimeline.path("venueHeld").asBoolean()).isFalse();
        long count = assignments.count();
        call(GET, "/inquiries/" + inquiry + "/recommended-vendors", coordinator, null, 200);
        call(POST, "/inquiries/" + inquiry + "/proposal", coordinator, proposal(), 200);
        assertThat(assignments.count()).isEqualTo(count); // Planning creates no commitments.
        assertThat(call(GET, "/inquiries/" + inquiry, client, null, 200).path("proposal").path("venue").asText()).isEqualTo(venue.getName());
        return inquiry;
    }

    private long acceptedInquiry() throws Exception {
        long inquiry = proposedInquiry();
        call(PATCH, "/inquiries/" + inquiry + "/accept", client, Map.of("categories", List.of("av", "security", "catering")), 200);
        assertThat(agreements.findById(inquiry)).isPresent()
                .get()
                .satisfies(agreement -> assertThat(agreement.getTermsSnapshot()).contains("\"totalEtb\":120000"));
        return inquiry;
    }

    private Map<String, Object> proposal() {
        return Map.of("venue", venue.getName(), "venueId", venue.getId(), "price", 120000,
                "terms", "Suggested arrangements; vendor offers follow acceptance",
                "categories", List.of("av", "security", "catering"));
    }

    private JsonNode convert(long inquiry, int expectedStatus) throws Exception {
        String receipt = signAndUpload(inquiry);
        assertNotice(coordinator, "Client signed the booking contract", "/coordinator/inquiries/" + inquiry);
        return call(POST, agreementPath(inquiry) + "/receipt/verify", coordinator,
                Map.of("receiptUploadedAt", receipt), expectedStatus);
    }

    private String agreementPath(long inquiry) { return "/inquiries/" + inquiry + "/booking-agreement"; }

    private void expireContractHolds(long inquiry) {
        var holds = bookings.findByVenueId(venue.getId()).stream()
                .filter(row -> ("contract:" + inquiry).equals(row.getHeldBy())).toList();
        holds.forEach(row -> row.setExpiresAt(java.time.LocalDateTime.now().minusSeconds(1)));
        bookings.saveAllAndFlush(holds);
    }

    @Test
    void signedContractProtectsEveryDateForSevenDaysAndReleasesOnExpiry() throws Exception {
        long first = acceptedInquiry(), second = acceptedInquiry();
        String receipt = signAndUpload(first);
        JsonNode agreement = call(GET, agreementPath(first), client, null, 200);
        java.time.Instant lastSignature = java.time.Instant.parse(agreement.path("coordinatorSignedAt").asText());
        assertThat(java.time.Duration.between(lastSignature,
                java.time.Instant.parse(agreement.path("paymentDueAt").asText())).toHours()).isEqualTo(168);
        assertThat(bookings.findByVenueId(venue.getId())).hasSize(4).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo(VenueBooking.BookingStatus.HELD);
            assertThat(row.getHeldBy()).isEqualTo("contract:" + first);
        });
        String heldDay = "/venues/availability/calendar?start=" + date + "&end=" + date + "&venueId=" + venue.getId();
        JsonNode held = call(GET, heldDay, client, null, 200).get(0);
        assertThat(held.path("available").asBoolean()).isFalse();
        assertThat(held.path("held").asBoolean()).isTrue();
        var overlappingRequest = Map.of("clientId", client.getId(), "clientName", client.getFullName(),
                "eventType", "conference", "eventDate", date.toString(), "preferredVenueId", venue.getId(),
                "expectedAttendees", 150, "tableSetup", "UNDECIDED");
        assertThat(call(POST, "/inquiries", client, overlappingRequest, 409).path("code").asText())
                .isEqualTo("VENUE_HELD");
        var requestWithoutRoom = Map.of("clientId", client.getId(), "clientName", client.getFullName(),
                "eventType", "conference", "eventDate", date.toString(),
                "expectedAttendees", 150, "tableSetup", "UNDECIDED");
        JsonNode savedRequest = call(POST, "/inquiries", client, requestWithoutRoom, 201);
        assertThat(savedRequest.path("id").asLong()).isPositive();
        Long heldId = bookings.findByVenueId(venue.getId()).get(0).getId();
        call(org.springframework.http.HttpMethod.DELETE, "/venues/holds/" + heldId, coordinator, null, 400);
        call(POST, agreementPath(first) + "/receipt/reject", coordinator,
                Map.of("reason", "Replace this test receipt", "receiptUploadedAt", receipt), 200);
        byte[] receiptBytes = new byte[5 * 1024 * 1024 + 1];
        System.arraycopy("%PDF-1.4".getBytes(java.nio.charset.StandardCharsets.UTF_8), 0, receiptBytes, 0, 8);
        var oversized = new org.springframework.mock.web.MockMultipartFile("receipt", "large.pdf", "application/pdf",
                receiptBytes);
        http.perform(MockMvcRequestBuilders.multipart("/api/v1" + agreementPath(first) + "/receipt")
                .file(oversized).header("Authorization", "Bearer " + jwt.generateJwtToken(client.getUsername(), "CLIENT")))
                .andExpect(status().isBadRequest());
        receipt = uploadReceipt(first, 200).path("receiptUploadedAt").asText();
        String revision = call(GET, agreementPath(second), client, null, 200).path("revision").asText();
        call(POST, agreementPath(second) + "/signature", client,
                Map.of("name", "Client", "revision", revision, "consent", true), 200);
        call(POST, agreementPath(second) + "/signature", coordinator,
                Map.of("name", "Coordinator", "revision", revision, "consent", true), 409);
        assertThat(agreements.findById(second).orElseThrow().getCoordinatorSignedAt()).isNull();
        assertThat(events.findByInquiryId(second)).isEmpty();
        expireContractHolds(first);
        JsonNode released = call(GET, heldDay, client, null, 200).get(0);
        assertThat(released.path("available").asBoolean()).isTrue();
        assertThat(released.path("held").asBoolean()).isFalse();
        call(POST, "/inquiries", client, overlappingRequest, 201);
        call(POST, agreementPath(second) + "/signature", coordinator,
                Map.of("name", "Coordinator", "revision", revision, "consent", true), 200);
        call(POST, agreementPath(first) + "/receipt/verify", coordinator,
                Map.of("receiptUploadedAt", receipt), 409);
        assertThat(events.findByInquiryId(first)).isEmpty();
    }

    private String signAndUpload(long inquiry) throws Exception {
        return signAndUpload(inquiry, coordinator);
    }

    private String signAndUpload(long inquiry, User assignedCoordinator) throws Exception {
        String path = agreementPath(inquiry);
        String revision = call(GET, path, client, null, 200).path("revision").asText();
        call(POST, path + "/signature", client, Map.of("name", client.getFullName(), "revision", revision, "consent", true), 200);
        call(POST, path + "/signature", assignedCoordinator,
                Map.of("name", assignedCoordinator.getFullName(), "revision", revision, "consent", true), 200);
        JsonNode uploaded = uploadReceipt(inquiry, 200);
        assertThat(uploaded.path("receiptSource").asText()).isEqualTo("telebirr");
        return uploaded.path("receiptUploadedAt").asText();
    }

    private JsonNode uploadReceipt(long inquiry, int expected) throws Exception {
        var file = new org.springframework.mock.web.MockMultipartFile("receipt", "receipt.pdf", "application/pdf",
                "%PDF-1.4 test fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var result = http.perform(MockMvcRequestBuilders.multipart("/api/v1" + agreementPath(inquiry) + "/receipt")
                .file(file).param("receiptSource", "telebirr")
                .header("Authorization", "Bearer " + jwt.generateJwtToken(client.getUsername(), "CLIENT")))
                .andExpect(status().is(expected)).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    @Test
    void workflowNotifiesTheRightAccountsAndPersistsReadState() throws Exception {
        VendorActor av = vendor("Notification AV", "av", 4.0, date.plusYears(1));
        VendorActor security = vendor("Notification Security", "security", 4.0, date.plusYears(1));
        long inquiry = acceptedInquiry();
        String inquiryLink = "/client/inquiries/" + inquiry;
        JsonNode clientInbox = call(GET, "/notifications", client, null, 200);
        assertThat(clientInbox.path("unreadCount").asLong()).isEqualTo(3);
        JsonNode proposal = nodes(clientInbox.path("items")).stream()
                .filter(item -> item.path("title").asText().equals("Your event proposal is ready"))
                .findFirst().orElseThrow();
        assertThat(proposal.path("path").asText()).isEqualTo(inquiryLink);
        assertThat(proposal.path("title").asText()).isEqualTo("Your event proposal is ready");
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000).times(1))
                .sendWorkflowNotification(org.mockito.ArgumentMatchers.argThat(notice ->
                        notice.recipient().equals(client.getEmail()) && notice.path().equals(inquiryLink)
                        && notice.title().equals("Your event proposal is ready")));

        String markRead = "/notifications/" + proposal.path("id").asLong() + "/read";
        call(PATCH, markRead, coordinator, null, 404);
        call(PATCH, markRead, client, null, 204);
        assertThat(call(GET, "/notifications", client, null, 200).path("unreadCount").asLong()).isEqualTo(2);

        String receipt = signAndUpload(inquiry);
        assertThat(nodes(call(GET, "/notifications", coordinator, null, 200).path("items")))
                .anyMatch(item -> item.path("title").asText().equals("Payment receipt ready to review"));
        long event = call(POST, agreementPath(inquiry) + "/receipt/verify", coordinator,
                Map.of("receiptUploadedAt", receipt), 200).path("id").asLong();
        JsonNode offer = currentOffer(event, "av");
        assertThat(nodes(call(GET, "/notifications", av.user(), null, 200).path("items")))
                .anyMatch(item -> item.path("path").asText().equals("/vendor/assignments/" + offer.path("id").asLong()));
        respond(offer, av.user(), "ACCEPTED");
        respond(currentOffer(event, "security"), security.user(), "ACCEPTED");
        assertThat(nodes(call(GET, "/notifications", client, null, 200).path("items")))
                .filteredOn(item -> item.path("title").asText().equals("Your event is confirmed")
                        && item.path("path").asText().equals("/client/events/" + event)).hasSize(1);
        assertNotice(av.user(), "Your assigned event is confirmed", "/vendor/assignments/" + offer.path("id").asLong());
        assertWorkflowEmail(client.getEmail(), "We received your event inquiry", inquiryLink);
        assertWorkflowEmail(coordinator.getEmail(), "Payment receipt ready to review", "/coordinator/inquiries/" + inquiry);
        assertWorkflowEmail(client.getEmail(), "Your event is confirmed", "/client/events/" + event);
        assertWorkflowEmail(av.user().getEmail(), "Your assigned event is confirmed", "/vendor/assignments/" + offer.path("id").asLong());
        call(PATCH, "/notifications/read-all", client, null, 204);
        assertThat(call(GET, "/notifications", client, null, 200).path("unreadCount").asLong()).isZero();
    }

    @Test
    void inquiryClosureAndVendorApplicationDecisionsSendEmail() throws Exception {
        long inquiry = submittedInquiry();
        call(PATCH, "/inquiries/" + inquiry + "/status?status=CLOSED", client, null, 200);
        assertWorkflowEmail(client.getEmail(), "Your event inquiry was closed", "/client/inquiries/" + inquiry);

        User admin = user("applications-email-admin", Role.ADMIN);
        for (String decision : List.of("approve", "reject")) {
            String email = "applications-" + decision + "-" + run + "@example.test";
            publicPost("/api/v1/vendor-applications", Map.of("companyName", "Applicant " + run,
                    "contactPerson", "Applicant", "email", email, "phone", "0911000000", "serviceCategory", "av",
                    "description", "Audio and video services", "password", "Fixture-only-password"), 200);
            var pending = nodes(call(GET, "/vendor-applications?status=PENDING", admin, null, 200));
            long id = pending.stream().filter(item -> item.path("email").asText().equals(email))
                    .findFirst().orElseThrow().path("id").asLong();
            String verificationToken = vendorVerificationToken(email);
            publicPost("/api/v1/vendor-applications/verify-email",
                    Map.of("token", verificationToken, "password", "Strong registration password"), 200);
            Object body = decision.equals("approve") ? Map.of("documentsVerified", true) : null;
            if (decision.equals("approve")) {
                call(POST, "/vendor-applications/" + id + "/approve", admin, Map.of(), 400);
            }
            JsonNode reviewed = call(POST, "/vendor-applications/" + id + "/" + decision, admin, body, 200);
            if (decision.equals("approve")) {
                String username = reviewed.path("username").asText();
                // The applicant already chose a password while verifying the email, so no setup link is sent.
                var approval = accountEmail(email, "Your vendor application was approved");
                assertThat(approval.message()).contains("Your username is " + username + ".");
                assertThat(approval.path()).isEqualTo("/login/vendor");
                JsonNode login = publicPost("/api/auth/login",
                        Map.of("username", username, "password", "Strong registration password"), 200);
                assertThat(login.path("role").asText()).isEqualTo("VENDOR");
            } else {
                assertWorkflowEmail(email, "Your vendor application was declined", null);
            }
        }
    }

    @Test
    void peopleCanTurnOffNotificationEmailsButKeepInAppNotifications() throws Exception {
        User person = user("quiet-client", Role.CLIENT);
        JsonNode updated = call(PATCH, "/users/me/email-notifications", person, Map.of("enabled", false), 200);
        assertThat(updated.path("emailNotifications").asBoolean()).isFalse();

        notifications.notifyUser(person.getId(), com.aicc.eventmanagement.entities.AppNotification.Destination.CLIENT_INQUIRY,
                1L, "Quiet test notice", "This stays in the app.");

        assertThat(call(GET, "/notifications", person, null, 200).path("unreadCount").asLong()).isEqualTo(1);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.after(1000).never())
                .sendWorkflowNotification(org.mockito.ArgumentMatchers.argThat(
                        notice -> "Quiet test notice".equals(notice.title())));
    }

    private String vendorVerificationToken(String recipient) {
        String prefix = "/vendor-application/verify-email#token=";
        var notice = accountEmail(recipient, "Verify your AICC vendor email");
        assertThat(notice.path()).startsWith(prefix);
        return notice.path().substring(prefix.length());
    }

    private String assertVendorSetupEmail(String recipient, String title, String username) {
        var notice = accountEmail(recipient, title);
        assertThat(notice.message()).contains("Your username is " + username + ".").contains("expires in 30 minutes");
        String prefix = "/reset-password#token=";
        assertThat(notice.path()).startsWith(prefix);
        return notice.path().substring(prefix.length());
    }

    private com.aicc.eventmanagement.services.NotificationService.EmailRequested accountEmail(String recipient, String title) {
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000)).sendWorkflowNotification(
                org.mockito.ArgumentMatchers.argThat(notice -> recipient.equals(notice.recipient())
                        && title.equals(notice.title()) && notice.accountSecurity()));
        var captured = org.mockito.ArgumentCaptor.forClass(com.aicc.eventmanagement.services.NotificationService.EmailRequested.class);
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.atLeastOnce()).sendWorkflowNotification(captured.capture());
        return captured.getAllValues().stream().filter(email -> recipient.equals(email.recipient())
                && title.equals(email.title())).findFirst().orElseThrow();
    }

    private void assertWorkflowEmail(String recipient, String title, String path) {
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000).times(1))
                .sendWorkflowNotification(org.mockito.ArgumentMatchers.argThat(
                        notice -> recipient.equals(notice.recipient()) && title.equals(notice.title())
                                && java.util.Objects.equals(path, notice.path())));
    }

    @Test
    void signingNameIsPrivateAndChangingItPreservesEarlierAgreement() throws Exception {
        String first = agreementPath(acceptedInquiry());
        String revision = call(GET, first, client, null, 200).path("revision").asText();
        call(POST, first + "/signature", client,
                Map.of("name", "First name", "revision", revision, "consent", false, "rememberName", true), 400);
        assertThat(users.findById(client.getId()).orElseThrow().getSavedSigningName()).isNull();
        call(POST, first + "/signature", client,
                Map.of("name", "First name", "revision", revision, "consent", true, "rememberName", true), 200);

        String second = agreementPath(acceptedInquiry());
        JsonNode offer = call(GET, second, client, null, 200);
        assertThat(offer.path("savedSigningName").asText()).isEqualTo("First name");
        assertThat(offer.path("clientSignature").isNull()).isTrue();
        assertThat(call(GET, second, coordinator, null, 200).path("savedSigningName").asText(null)).isNull();

        call(POST, second + "/signature", client,
                Map.of("name", "Updated name", "revision", offer.path("revision").asText(),
                        "consent", true, "rememberName", true), 200);
        assertThat(users.findById(client.getId()).orElseThrow().getSavedSigningName()).isEqualTo("Updated name");
        assertThat(call(GET, first, client, null, 200).path("clientSignature").asText()).isEqualTo("First name");
    }

    @Test
    void uploadedSignatureIsValidatedAndCanBeReusedOnAnotherAgreement() throws Exception {
        String path = agreementPath(acceptedInquiry());
        String nextPath = agreementPath(acceptedInquiry());
        String revision = call(GET, path, client, null, 200).path("revision").asText();
        call(POST, path + "/signature", client,
                Map.of("name", "Client", "revision", revision, "consent", true, "image", "aW52YWxpZA=="), 400);
        assertThat(call(GET, path, client, null, 200).path("clientSignedAt").isNull()).isTrue();

        var image = new BufferedImage(30, 12, BufferedImage.TYPE_INT_ARGB);
        for (int x = 3; x < 25; x++) image.setRGB(x, x / 3, 0xff000000);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        String encoded = Base64.getEncoder().encodeToString(output.toByteArray());
        call(POST, path + "/signature", client,
                Map.of("name", "Client", "revision", revision, "consent", true, "image", encoded, "rememberImage", true), 200);
        JsonNode signed = call(POST, path + "/signature", coordinator,
                Map.of("name", "Coordinator", "revision", revision, "consent", true, "image", encoded), 200);
        assertThat(signed.path("state").asText()).isEqualTo("AWAITING_RECEIPT");
        JsonNode saved = call(GET, path, client, null, 200);
        for (String field : List.of("clientSignatureImage", "coordinatorSignatureImage")) {
            byte[] stored = Base64.getDecoder().decode(saved.path(field).asText());
            BufferedImage restored = ImageIO.read(new ByteArrayInputStream(stored));
            assertThat(restored.getRGB(0, 0)).isEqualTo(0);
            assertThat(restored.getRGB(9, 3)).isEqualTo(0xff000000);
        }
        JsonNode next = call(GET, nextPath, client, null, 200);
        String savedImage = next.path("savedSignatureImage").asText();
        assertThat(savedImage).isEqualTo(saved.path("clientSignatureImage").asText());
        assertThat(next.path("clientSignatureImage").isNull()).isTrue();
        assertThat(call(GET, nextPath, coordinator, null, 200).path("savedSignatureImage").isNull()).isTrue();
        JsonNode reused = call(POST, nextPath + "/signature", client,
                Map.of("name", "Client", "revision", next.path("revision").asText(), "consent", true, "image", savedImage), 200);
        assertThat(reused.path("clientSignatureImage").asText()).isEqualTo(savedImage);
    }

    @Test
    void coordinatorFirstSignatureNotifiesTheClientAndRepeatedSignaturesDoNotSendAgain() throws Exception {
        long inquiry = acceptedInquiry();
        String path = agreementPath(inquiry);
        String revision = call(GET, path, coordinator, null, 200).path("revision").asText();
        var signature = Map.of("name", "Coordinator", "revision", revision, "consent", true);
        call(POST, path + "/signature", coordinator, signature, 200);
        call(POST, path + "/signature", coordinator, signature, 200);
        assertNotice(client, "AICC signed your booking contract", "/client/inquiries/" + inquiry);
        assertThat(nodes(call(GET, "/notifications", client, null, 200).path("items")))
                .filteredOn(item -> item.path("title").asText().equals("AICC signed your booking contract")).hasSize(1);
        var clientSignature = Map.of("name", "Client", "revision", revision, "consent", true);
        call(POST, path + "/signature", client, clientSignature, 200);
        call(POST, path + "/signature", client, clientSignature, 200);
        assertNotice(coordinator, "Client signed the booking contract", "/coordinator/inquiries/" + inquiry);
        assertNotice(client, "Contract signed", "/client/inquiries/" + inquiry);
        assertThat(nodes(call(GET, "/notifications", coordinator, null, 200).path("items")))
                .filteredOn(item -> item.path("title").asText().equals("Client signed the booking contract")).hasSize(1);
    }

    @Test
    void expiredContractHoldNotifiesBothPartiesOnceEvenWhenRemindersWerePaused() throws Exception {
        long inquiry = acceptedInquiry();
        signAndUpload(inquiry);
        call(PATCH, "/booking-followups/" + inquiry + "/pause", coordinator, Map.of("paused", true), 200);
        var agreement = agreements.findById(inquiry).orElseThrow();
        var deadline = (agreement.getClientSignedAt().isAfter(agreement.getCoordinatorSignedAt())
                ? agreement.getClientSignedAt() : agreement.getCoordinatorSignedAt()).plus(java.time.Duration.ofDays(7));
        followups.process(inquiry, deadline.minusSeconds(1));
        assertThat(nodes(call(GET, "/notifications", client, null, 200).path("items")))
                .noneMatch(item -> item.path("title").asText().equals("Your venue hold expired"));
        followups.process(inquiry, deadline.plusSeconds(1));
        followups.process(inquiry, deadline.plusSeconds(120));
        assertNotice(client, "Your venue hold expired", "/client/inquiries/" + inquiry);
        assertNotice(coordinator, "A venue hold expired", "/coordinator/inquiries/" + inquiry);
        assertThat(nodes(call(GET, "/notifications", client, null, 200).path("items")))
                .filteredOn(item -> item.path("title").asText().equals("Your venue hold expired")).hasSize(1);
        assertThat(followupStates.findById(inquiry).orElseThrow().getSentCount()).isEqualTo(1);
        assertThat(inquiries.findById(inquiry).orElseThrow().getStatus()).isEqualTo(EventStatus.PROPOSAL_ACCEPTED);
        assertThat(events.findByInquiryId(inquiry)).isEmpty();
    }

    @Test
    void rolledBackActionsNeitherSaveNotificationsNorSendEmail() throws Exception {
        String title = "Rolled back notice " + run;
        new org.springframework.transaction.support.TransactionTemplate(assistanceTransactions).executeWithoutResult(tx -> {
            notifications.notifyUser(client.getId(), com.aicc.eventmanagement.entities.AppNotification.Destination.CLIENT_EVENT,
                    999L, title, "This action must roll back.");
            tx.setRollbackOnly();
        });
        assertThat(nodes(call(GET, "/notifications", client, null, 200).path("items")))
                .noneMatch(item -> item.path("title").asText().equals(title));
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.after(300).never())
                .sendWorkflowNotification(org.mockito.ArgumentMatchers.argThat(notice -> notice.title().equals(title)));
    }

    private void assertNotice(User recipient, String title, String path) throws Exception {
        assertThat(nodes(call(GET, "/notifications", recipient, null, 200).path("items")))
                .anyMatch(item -> item.path("title").asText().equals(title) && item.path("path").asText().equals(path));
        org.mockito.Mockito.verify(workflowEmail, org.mockito.Mockito.timeout(5000).atLeastOnce())
                .sendWorkflowNotification(org.mockito.ArgumentMatchers.argThat(notice ->
                        notice.recipient().equals(recipient.getEmail()) && notice.title().equals(title) && notice.path().equals(path)));
    }

    @Test
    void onlyTheAssignedCoordinatorCanBookAfterBothSignAndPaymentIsReviewed() throws Exception {
        long inquiry = acceptedInquiry();
        String path = agreementPath(inquiry);
        User outsider = user("other-coordinator", Role.COORDINATOR);
        User admin = user("booking-admin", Role.ADMIN);
        String report = "/admin/dashboard/revenue?months=3";
        String lifecycle = "/admin/dashboard/lifecycle";
        call(GET, lifecycle, coordinator, null, 403);
        JsonNode stagesBefore = call(GET, lifecycle, admin, null, 200);
        assertThat(stagesBefore.path("inquiries").path("PROPOSAL_ACCEPTED").asLong()).isPositive();
        call(GET, report, coordinator, null, 403);
        JsonNode before = call(GET, report, admin, null, 200);
        assertThat(before.path("monthly").size()).isEqualTo(3);
        assertThat(call(POST, "/inquiries/" + inquiry + "/convert", coordinator, Map.of("name", "Bypass"), 400)
                .path("code").asText()).isEqualTo("BOOKING_AGREEMENT_REQUIRED");
        call(PATCH, "/inquiries/" + inquiry + "/status?status=EVENT_CREATED", coordinator, null, 400);
        uploadReceipt(inquiry, 400);
        assertThat(bookings.findByVenueId(venue.getId())).isEmpty();

        JsonNode draft = call(GET, path, client, null, 200);
        assertThat(draft.path("terms").path("totalEtb").asInt()).isEqualTo(120000);
        String revision = draft.path("revision").asText();
        call(POST, path + "/signature", client, Map.of("name", "Client", "revision", "outdated", "consent", true), 400);
        call(POST, path + "/signature", client, Map.of("name", "Client", "revision", revision, "consent", true), 200);
        uploadReceipt(inquiry, 400);
        call(POST, path + "/signature", outsider, Map.of("name", "Other", "revision", revision, "consent", true), 403);
        call(POST, path + "/signature", coordinator, Map.of("name", "Coordinator", "revision", revision, "consent", true), 200);
        JsonNode signed = call(GET, report, admin, null, 200);
        assertThat(signed.path("awaitingReceipt").path("totalEtb").asLong())
                .isEqualTo(before.path("awaitingReceipt").path("totalEtb").asLong() + 120000);
        JsonNode uploaded = uploadReceipt(inquiry, 200);
        JsonNode pending = call(GET, report, admin, null, 200);
        assertThat(pending.path("verified")).isEqualTo(before.path("verified"));
        assertThat(pending.path("awaitingReceipt")).isEqualTo(before.path("awaitingReceipt"));
        assertThat(pending.path("awaitingReview").path("totalEtb").asLong())
                .isEqualTo(before.path("awaitingReview").path("totalEtb").asLong() + 120000);
        var verification = Map.of("receiptUploadedAt", uploaded.path("receiptUploadedAt").asText());
        call(POST, path + "/receipt/verify", outsider, verification, 403);
        call(POST, path + "/receipt/verify", admin, verification, 403);
        assertThat(bookings.findByVenueId(venue.getId())).hasSize(4)
                .allSatisfy(row -> assertThat(row.getStatus()).isEqualTo(VenueBooking.BookingStatus.HELD));
        call(POST, path + "/receipt/reject", coordinator, Map.of("reason", "Amount not visible", "receiptUploadedAt", uploaded.path("receiptUploadedAt").asText()), 200);
        call(POST, path + "/receipt/verify", coordinator, verification, 400);
        JsonNode replacement = uploadReceipt(inquiry, 200);
        call(POST, path + "/receipt/verify", coordinator, verification, 400);
        call(POST, path + "/receipt/verify", coordinator,
                Map.of("receiptUploadedAt", replacement.path("receiptUploadedAt").asText()), 200);
        assertThat(bookings.findByVenueId(venue.getId())).hasSize(4);
        assertThat(call(GET, path, client, null, 200).path("state").asText()).isEqualTo("BOOKED");
        JsonNode stagesAfter = call(GET, lifecycle, admin, null, 200);
        assertThat(stagesAfter.path("inquiries").path("PROPOSAL_ACCEPTED").asLong())
                .isEqualTo(stagesBefore.path("inquiries").path("PROPOSAL_ACCEPTED").asLong() - 1);
        assertThat(nodes(stagesAfter.path("events")).stream().mapToLong(JsonNode::asLong).sum())
                .isEqualTo(nodes(stagesBefore.path("events")).stream().mapToLong(JsonNode::asLong).sum() + 1);
        JsonNode after = call(GET, report, admin, null, 200);
        assertThat(after.path("awaitingReview")).isEqualTo(before.path("awaitingReview"));
        assertThat(after.path("verified").path("totalEtb").asLong())
                .isEqualTo(before.path("verified").path("totalEtb").asLong() + 120000);
        assertThat(after.path("monthly").get(2).path("totalEtb").asLong())
                .isEqualTo(before.path("monthly").get(2).path("totalEtb").asLong() + 120000);
        assertThat(nodes(after.path("byVenue"))).anySatisfy(row -> {
            assertThat(row.path("label").asText()).isEqualTo(venue.getName());
            assertThat(row.path("totalEtb").asLong()).isEqualTo(120000);
        });
    }

    @Test
    void exhibitionAndMeetingWindowsAreUsedForTheContractAndEveryBookedDay() throws Exception {
        date = LocalDate.now().plusDays(14);
        User admin = user("outlook-admin", Role.ADMIN);
        String outlookPath = "/admin/dashboard/outlook";
        call(GET, outlookPath, coordinator, null, 403);
        for (String type : List.of("exhibition", "meeting")) {
            int venueBuffer = type.equals("meeting") ? 2 : 0;
            Venue hall = venues.save(Venue.builder().name(type + " hall " + run).capacity(300)
                    .setupBufferDays(venueBuffer).teardownBufferDays(venueBuffer).active(true).build());
            long inquiry = call(POST, "/inquiries", client, Map.of("clientId", client.getId(),
                    "clientName", client.getFullName(), "eventType", type, "eventDate", date.toString(),
                    "expectedAttendees", 100, "requestedCategories", List.of("venue")), 201).path("id").asLong();
            call(POST, "/inquiries/" + inquiry + "/proposal", coordinator, Map.of("venue", hall.getName(),
                    "venueId", hall.getId(), "price", 50000, "terms", "Full window", "categories", List.of("venue")), 200);
            call(PATCH, "/inquiries/" + inquiry + "/accept", client, null, 200);
            JsonNode terms = call(GET, agreementPath(inquiry), client, null, 200).path("terms");
            LocalDate from = type.equals("meeting") ? date.minusDays(1) : date;
            int days = type.equals("meeting") ? 3 : 7;
            assertThat(terms.path("bookedFrom").asText()).isEqualTo(from.toString());
            assertThat(terms.path("bookedThrough").asText()).isEqualTo(from.plusDays(days - 1).toString());
            convert(inquiry, 200);
            assertThat(bookings.findByVenueId(hall.getId())).extracting(VenueBooking::getBookingDate)
                    .containsExactlyInAnyOrderElementsOf(from.datesUntil(from.plusDays(days)).toList());
            JsonNode outlook = call(GET, outlookPath, admin, null, 200);
            assertThat(nodes(outlook.path("venues"))).anySatisfy(row -> {
                assertThat(row.path("id").asLong()).isEqualTo(hall.getId());
                assertThat(row.path("reservedDays").asLong()).isEqualTo(days);
            });
        }
    }

    private void respond(JsonNode offer, User actor, String response) throws Exception {
        call(PATCH, "/assignments/" + offer.path("id").asLong() + "/respond", actor,
                Map.of("response", response, "declineReason", "Unavailable crew"), 200);
    }

    private JsonNode offers(long event) throws Exception { return call(GET, "/assignments/event/" + event, coordinator, null, 200); }
    private JsonNode checklist(long event) throws Exception { return call(GET, "/checklists/event/" + event, coordinator, null, 200); }
    private JsonNode currentOffer(long event, String category) throws Exception {
        return nodes(offers(event)).stream().filter(item -> item.path("serviceCategory").asText().equals(category))
                .max(Comparator.comparingLong(item -> item.path("id").asLong())).orElseThrow();
    }
    private JsonNode byCategory(JsonNode rows, String category) { return nodes(rows).stream().filter(item -> item.path("category").asText().equals(category)).findFirst().orElseThrow(); }
    private JsonNode task(JsonNode rows, long id) { return nodes(rows).stream().filter(item -> item.path("id").asLong() == id).findFirst().orElseThrow(); }
    private List<JsonNode> nodes(JsonNode array) { return StreamSupport.stream(array.spliterator(), false).toList(); }
    private void assertEventStatus(long event, String expected) throws Exception { assertThat(call(GET, "/events/" + event, coordinator, null, 200).path("status").asText()).isEqualTo(expected); }

    private JsonNode call(HttpMethod method, String path, User actor, Object body, int expectedStatus) throws Exception {
        var request = MockMvcRequestBuilders.request(method, "/api/v1" + path)
                .header("Authorization", "Bearer " + jwt.generateJwtToken(actor.getUsername(), actor.getRole().name()));
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        var result = http.perform(request).andExpect(status().is(expectedStatus)).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private User user(String name, Role role) {
        return users.save(User.builder().username(name + "-" + run + "-" + UUID.randomUUID().toString().substring(0, 4))
                .fullName(name + " " + run).email(name + "-" + run + "@example.test")
                .passwordHash("not-used-jwt-test").role(role).isActive(true).build());
    }

    private VendorActor vendor(String name, String category, double rating, LocalDate insuranceExpiry) {
        User actor = user(name.replace(" ", "-"), Role.VENDOR);
        Vendor vendor = vendors.save(Vendor.builder().userId(actor.getId()).companyName(name + " " + run)
                .serviceCategory(category).rating(rating).email(actor.getEmail()).isActive(true)
                .insuranceExpiryDate(insuranceExpiry).build());
        return new VendorActor(vendor, actor);
    }

    private record VendorActor(Vendor vendor, User user) { }
}
