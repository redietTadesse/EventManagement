
package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.entities.VendorAssignment;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.enums.SelectionReason;
import com.aicc.eventmanagement.enums.VendorAssignmentStatus;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.payload.VendorTrailResponse;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.repositories.VendorBookedDateRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VendorServiceAssignmentSafetyTest {

    @Mock private VendorRepository vendorRepository;
    @Mock private VendorBookedDateRepository bookedDateRepository;
    @Mock private VendorAssignmentRepository assignmentRepository;
    @Mock private EventRepository eventRepository;
    @Mock private UserRepository userRepository;
    @Mock private ApplicationEventPublisher eventPublisher;
    @org.mockito.Spy private WorkflowEngine workflowEngine = new WorkflowEngine();
    @Mock private VendorRankingService rankingService;
    @Mock private VendorEligibilityService eligibilityService;
    @Mock private VendorRatingService ratingService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private NotificationService notifications;

    @Mock private AutomaticAssistance assistance;

    @InjectMocks private VendorService vendorService;

    @BeforeEach
    void allowEligibleVendorByDefault() {
        workflowEngine.init();
        when(eligibilityService.evaluate(
                any(),
                anyString(),
                any(),
                any(),
                any(),
                anyString(),
                anySet()
        )).thenReturn(
                new VendorEligibilityService.EligibilityResult(true, null, null)
        );
    }

    private Event event() {
        Inquiry inquiry = Inquiry.builder()
                .id(2L)
                .eventType("conference")
                .eventDate(LocalDate.of(2027, 2, 1))
                .build();

        return Event.builder()
                .id(1L)
                .name("Test event")
                .status(EventStatus.AWAITING_VENDORS)
                .requiredCategories("av")
                .inquiry(inquiry)
                .build();
    }

    private Vendor vendor(
            Long id,
            String category,
            boolean active,
            LocalDate insuranceExpiry
    ) {
        return Vendor.builder()
                .id(id)
                .companyName("Vendor " + id)
                .serviceCategory(category)
                .isActive(active)
                .insuranceExpiryDate(insuranceExpiry)
                .build();
    }

    private void stubEventAndVendor(Event event, Vendor vendor) {
        when(eventRepository.findByIdForUpdate(event.getId())).thenReturn(Optional.of(event));
        when(vendorRepository.findById(vendor.getId())).thenReturn(Optional.of(vendor));
    }

    @Test
    void initialOfferUsesTheAcceptedProposalVendorBeforeGeneralRanking() {
        Event event = event();
        Vendor chosen = vendor(14L, "av", true, null);
        event.getInquiry().setProposal("{\"vendorShortlist\":[{\"category\":\"av\",\"vendors\":[{\"id\":14}]}]}");
        when(vendorRepository.findById(14L)).thenReturn(Optional.of(chosen));
        when(assignmentRepository.saveAll(anyList())).thenAnswer(invocation -> invocation.getArgument(0));
        var offers = vendorService.autoAssignForEvent(event);
        assertThat(offers).hasSize(1);
        assertThat(offers.get(0).getVendor()).isSameAs(chosen);
        assertThat(offers.get(0).getStatus()).isEqualTo(VendorAssignmentStatus.PENDING);
        assertThat(offers.get(0).getDecisionSnapshot()).contains("accepted proposal");
        org.mockito.Mockito.verifyNoInteractions(rankingService);
    }

    @Test
    void explicitClientPreferenceStillComesBeforeProposalChoices() {
        Event event = event();
        Vendor chosen = vendor(15L, "av", true, null);
        event.getInquiry().setPreferredVendorIds("[15]");
        event.getInquiry().setProposal("{\"vendorShortlist\":{\"av\":[14]}}");
        when(vendorRepository.findById(15L)).thenReturn(Optional.of(chosen));
        when(assignmentRepository.saveAll(anyList())).thenAnswer(invocation -> invocation.getArgument(0));
        var offers = vendorService.autoAssignForEvent(event);
        assertThat(offers.get(0).getVendor()).isSameAs(chosen);
        assertThat(offers.get(0).getSelectionReason()).isEqualTo(SelectionReason.CLIENT_PREFERRED);
    }

    @Test
    void manualAssignmentSurfacesTheSharedEligibilityDecision() {
        Event event = event();

        Vendor vendor = vendor(
                4L,
                "av",
                false,
                event.getInquiry().getEventDate().plusDays(1)
        );

        stubEventAndVendor(event, vendor);

        when(eligibilityService.evaluate(
                vendor,
                "av",
                event.getInquiry().getEventDate(),
                event.getInquiry().getEndDate(),
                1L,
                "conference",
                java.util.Set.of()
        )).thenReturn(
                new VendorEligibilityService.EligibilityResult(
                        false,
                        "VENDOR_INACTIVE",
                        "Inactive vendor"
                )
        );

        assertThatThrownBy(() ->
                vendorService.manualAssign(
                        1L, "av", 4L, "Reason", null, 9L, "coord"
                )
        )
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Inactive");
    }

    @Test
    void manualAssignmentAllowsMissingInsuranceWhenSharedPolicyAllowsIt() {
        Event event = event();

        Vendor vendor = vendor(4L, "av", true, null);

        stubEventAndVendor(event, vendor);

        when(eligibilityService.evaluate(
                vendor,
                "av",
                event.getInquiry().getEventDate(),
                event.getInquiry().getEndDate(),
                1L,
                "conference",
                java.util.Set.of()
        )).thenReturn(
                new VendorEligibilityService.EligibilityResult(true, null, null)
        );

        when(assignmentRepository.findByEventIdAndServiceCategory(1L, "av"))
                .thenReturn(List.of());

        when(assignmentRepository.save(any(VendorAssignment.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        when(assignmentRepository.findByEventId(1L))
                .thenReturn(List.of());

        var assignment = vendorService.manualAssign(
                1L, "av", 4L, "Reason", null, 9L, "coord"
        );

        assertThat(assignment.getStatus())
                .isEqualTo(VendorAssignmentStatus.PENDING);
    }

    @Test
    void manualAssignmentStoresTheReasonAndCoordinatorIdentity() {
        Event event = event();

        Vendor vendor = vendor(
                4L,
                "av",
                true,
                event.getInquiry().getEventDate().plusDays(1)
        );

        stubEventAndVendor(event, vendor);

        when(bookedDateRepository.existsByVendorIdAndBookedDate(
                4L,
                event.getInquiry().getEventDate()
        )).thenReturn(false);

        when(assignmentRepository.hasActiveAssignmentOnDate(
                4L,
                event.getInquiry().getEventDate()
        )).thenReturn(false);

        when(assignmentRepository.findByEventIdAndServiceCategory(
                1L,
                "av"
        )).thenReturn(List.of());

        AtomicReference<VendorAssignment> saved = new AtomicReference<>();

        when(assignmentRepository.save(any(VendorAssignment.class)))
                .thenAnswer(invocation -> {
                    VendorAssignment assignment = invocation.getArgument(0);
                    assignment.setId(12L);
                    saved.set(assignment);
                    return assignment;
                });

        when(assignmentRepository.findByEventId(1L))
                .thenAnswer(invocation ->
                        saved.get() == null
                                ? List.of()
                                : List.of(saved.get())
                );

        VendorAssignment assignment = vendorService.manualAssign(
                1L,
                "av",
                4L,
                "Client requested their usual AV vendor",
                null,
                9L,
                "coordinator.user"
        );

        assertThat(assignment.getSelectionReason())
                .isEqualTo(SelectionReason.COORDINATOR_MANUAL);

        assertThat(assignment.getDecisionSnapshot())
                .contains("Client requested their usual AV vendor")
                .contains("coordinator.user")
                .contains("\"userId\":9");

        verify(eventRepository).save(event);
    }

    @Test
    void reassignmentPersistsTheSelectedDecisionSnapshotAndExposesItInTrail() {
        Event event = event();

        Vendor oldVendor = vendor(
                3L,
                "av",
                true,
                event.getInquiry().getEventDate().plusDays(2)
        );

        Vendor replacement = vendor(
                4L,
                "av",
                true,
                event.getInquiry().getEventDate().plusDays(2)
        );

        VendorAssignment failed = VendorAssignment.builder()
                .id(10L)
                .event(event)
                .vendor(oldVendor)
                .vendorName(oldVendor.getCompanyName())
                .serviceCategory("av")
                .status(VendorAssignmentStatus.DECLINED)
                .selectionReason(SelectionReason.TOP_RATED)
                .build();

        String snapshot =
                "{\"selectedVendorId\":4,\"considered\":[{\"vendorName\":\"Vendor 4\",\"score\":82.5,\"status\":\"Selected\"}]}";

        when(rankingService.selectForEvent(
                1L,
                "conference",
                "av",
                event.getInquiry().getEventDate(),
                event.getInquiry().getEndDate()
        )).thenReturn(Optional.of(
                new VendorRankingService.Selection(
                        replacement,
                        0.825,
                        SelectionReason.LEAST_LOADED,
                        snapshot
                )
        ));

        when(assignmentRepository.save(any(VendorAssignment.class)))
                .thenAnswer(invocation -> {
                    VendorAssignment assignment = invocation.getArgument(0);
                    assignment.setId(11L);
                    return assignment;
                });

        vendorService.advanceAfterFailedAttempt(failed, Role.VENDOR);

        ArgumentCaptor<VendorAssignment> captor =
                ArgumentCaptor.forClass(VendorAssignment.class);

        verify(assignmentRepository).save(captor.capture());

        VendorAssignment reassigned = captor.getValue();

        assertThat(reassigned.getVendor()).isSameAs(replacement);
        assertThat(reassigned.getDecisionSnapshot()).isEqualTo(snapshot);

        when(eventRepository.findById(1L))
                .thenReturn(Optional.of(event));

        when(assignmentRepository.findByEventId(1L))
                .thenReturn(List.of(failed, reassigned));

        VendorTrailResponse.Attempt latest = vendorService
                .getVendorTrail(1L)
                .categories()
                .get(0)
                .attempts()
                .get(1);

        assertThat(latest.decisionSnapshot()).isEqualTo(snapshot);
    }

    @Test
    void replacementOfferTriesTheNextPreferredVendorBeforeRanking() {
        Event event = event();
        Vendor first = vendor(15L, "av", true, null);
        Vendor second = vendor(16L, "av", true, null);
        event.getInquiry().setPreferredVendorIds("[15,16]");
        VendorAssignment failed = VendorAssignment.builder()
                .id(10L).event(event).vendor(first).vendorName(first.getCompanyName())
                .serviceCategory("av").status(VendorAssignmentStatus.DECLINED)
                .selectionReason(SelectionReason.CLIENT_PREFERRED).build();
        when(assignmentRepository.findTriedVendorIds(1L, "av")).thenReturn(List.of(15L));
        when(vendorRepository.findById(16L)).thenReturn(Optional.of(second));
        when(assignmentRepository.save(any(VendorAssignment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        vendorService.advanceAfterFailedAttempt(failed, Role.VENDOR);

        ArgumentCaptor<VendorAssignment> captor = ArgumentCaptor.forClass(VendorAssignment.class);
        verify(assignmentRepository).save(captor.capture());
        assertThat(captor.getValue().getVendor()).isSameAs(second);
        assertThat(captor.getValue().getSelectionReason()).isEqualTo(SelectionReason.CLIENT_PREFERRED);
        org.mockito.Mockito.verifyNoInteractions(rankingService);
    }

    @Test
    void exhaustedRankingFlagsTheServiceWithoutCreatingAnotherOffer() {
        Event event = event();

        Vendor oldVendor = vendor(
                3L,
                "av",
                true,
                event.getInquiry().getEventDate().plusDays(2)
        );

        VendorAssignment failed = VendorAssignment.builder()
                .id(10L).event(event).vendor(oldVendor).vendorName(oldVendor.getCompanyName())
                .serviceCategory("av").status(VendorAssignmentStatus.DECLINED).build();
        when(rankingService.selectForEvent(1L, "conference", "av", event.getInquiry().getEventDate(), event.getInquiry().getEndDate()))
                .thenReturn(Optional.empty());

        vendorService.advanceAfterFailedAttempt(failed, Role.VENDOR);

        verify(assignmentRepository, org.mockito.Mockito.never()).save(any(VendorAssignment.class));
        assertThat(event.getUnfilledCategories()).isEqualTo("av");
    }

    @Test
    void noOtherVendorIsAskedAfterTheEventHasEnded() {
        Event event = event();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Africa/Addis_Ababa"));
        event.getInquiry().setEventDate(today.minusDays(5));
        event.getInquiry().setEndDate(today.minusDays(1));
        event.getInquiry().setPreferredVendorIds("[15,16]");
        VendorAssignment failed = VendorAssignment.builder()
                .id(10L).event(event).vendor(vendor(15L, "av", true, null)).vendorName("Vendor 15")
                .serviceCategory("av").status(VendorAssignmentStatus.EXPIRED).build();

        vendorService.advanceAfterFailedAttempt(failed, Role.VENDOR);

        verify(assignmentRepository, org.mockito.Mockito.never()).save(any(VendorAssignment.class));
        org.mockito.Mockito.verifyNoInteractions(rankingService);
        assertThat(event.getUnfilledCategories()).isEqualTo("av");
    }

    @Test
    void theNextVendorIsStillAskedOnTheLastEventDay() {
        Event event = event();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Africa/Addis_Ababa"));
        event.getInquiry().setEventDate(today.minusDays(4));
        event.getInquiry().setEndDate(today);
        Vendor next = vendor(16L, "av", true, null);
        event.getInquiry().setPreferredVendorIds("[15,16]");
        when(assignmentRepository.findTriedVendorIds(1L, "av")).thenReturn(List.of(15L));
        when(vendorRepository.findById(16L)).thenReturn(Optional.of(next));
        when(assignmentRepository.save(any(VendorAssignment.class))).thenAnswer(invocation -> invocation.getArgument(0));
        VendorAssignment failed = VendorAssignment.builder()
                .id(10L).event(event).vendor(vendor(15L, "av", true, null)).vendorName("Vendor 15")
                .serviceCategory("av").status(VendorAssignmentStatus.EXPIRED)
                .selectionReason(SelectionReason.CLIENT_PREFERRED).build();

        vendorService.advanceAfterFailedAttempt(failed, Role.VENDOR);

        ArgumentCaptor<VendorAssignment> captor = ArgumentCaptor.forClass(VendorAssignment.class);
        verify(assignmentRepository).save(captor.capture());
        assertThat(captor.getValue().getVendor()).isSameAs(next);
    }
}
