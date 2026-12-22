package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.entities.Venue;
import com.aicc.eventmanagement.entities.VenueBooking;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.VenueBookingRepository;
import com.aicc.eventmanagement.repositories.VenueRepository;
import com.aicc.eventmanagement.repositories.VenueUnavailableDateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VenueServiceTest {

    @Mock private VenueRepository venueRepository;
    @Mock private jakarta.persistence.EntityManager entityManager;
    @Mock private EventRepository eventRepository;
    @Mock private VenueBookingRepository venueBookingRepository;
    @Mock private VenueUnavailableDateRepository unavailableDateRepository;
    @InjectMocks private VenueService venueService;

    private Venue venue() {
        return Venue.builder().id(7L).name("Main Hall").setupBufferDays(0).teardownBufferDays(0).build();
    }

    private Venue meetingRoom03() {
        return Venue.builder()
                .id(3L)
                .name("Meeting Room 03")
                .capacity(288)
                .layoutCapacities("{\"THEATRE\":288,\"CLASSROOM\":132,\"BANQUET\":250,\"CABARET\":175}")
                .setupBufferDays(1)
                .teardownBufferDays(1)
                .active(true)
                .build();
    }

    @Test
    void proposalChecksTheTeardownDayAndOnlyIgnoresItsOwnHold() {
        LocalDate start = LocalDate.of(2027, 1, 10);
        LocalDate end = start.plusDays(1);
        Venue room = Venue.builder().id(3L).name("Meeting Room 03").active(true).capacity(288)
                .layoutCapacities("{\"CLASSROOM\":132}").setupBufferDays(1).teardownBufferDays(1).build();
        when(venueRepository.findById(room.getId())).thenReturn(Optional.of(room));
        VenueBooking hold = VenueBooking.builder().venue(room).bookingDate(end.plusDays(1))
                .status(VenueBooking.BookingStatus.HELD).heldBy("contract:5").build();
        when(venueBookingRepository.findBlockingRowsInRange(
                org.mockito.ArgumentMatchers.eq(start.minusDays(1)), org.mockito.ArgumentMatchers.eq(end.plusDays(1)), any()))
                .thenReturn(List.of(hold));

        venueService.requireAvailableForProposal(room.getId(), start, end, 100, "meeting", "CLASSROOM", 5L);
        assertThatThrownBy(() -> venueService.requireAvailableForProposal(
                room.getId(), start, end, 100, "meeting", "CLASSROOM", null))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Meeting Room 03");
    }

    @Test
    void confirmedBookingMakesVenueUnavailable() {
        LocalDate date = LocalDate.of(2027, 1, 10);
        when(venueRepository.findById(7L)).thenReturn(Optional.of(venue()));
        when(venueBookingRepository.countBlockingRowsForVenueExcludingEvent(
                eq(7L), eq(date), eq(date), eq(-1L), any(LocalDateTime.class))).thenReturn(1L);

        assertThat(venueService.isVenueAvailable(7L, date)).isFalse();
        verify(eventRepository, never()).countVenueEventsInRangeExcludingEvent(
                any(), any(), any(), any(), anyLong());
    }

    @Test
    void fallsBackToLegacyEventBookingsWhenNoBookingRowExists() {
        LocalDate date = LocalDate.of(2027, 1, 10);
        when(venueRepository.findById(7L)).thenReturn(Optional.of(venue()));
        when(eventRepository.countVenueEventsInRangeExcludingEvent(
                any(), any(), any(), any(), anyLong())).thenReturn(1L);

        assertThat(venueService.isVenueAvailable(7L, date)).isFalse();
    }

    @Test
    void refusesToCreateASecondConfirmedBooking() {
        LocalDate date = LocalDate.of(2027, 1, 10);
        when(venueRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(venue()));
        when(eventRepository.findById(11L)).thenReturn(Optional.of(Event.builder().id(11L).build()));
        when(venueBookingRepository.countConfirmedBookingsInRange(7L, date, date)).thenReturn(1L);

        assertThatThrownBy(() -> venueService.bookVenue(7L, 11L, date, date))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("already booked");
        verify(venueBookingRepository, never()).saveAll(any());
    }

    @Test
    void bookVenueRejectsLayoutCapacityOverflowEvenWithinRoomMaximum() {
        LocalDate date = LocalDate.of(2027, 3, 15);
        Venue room03 = meetingRoom03();
        Inquiry inquiry = Inquiry.builder().id(5L).eventType("conference").tableSetup("CLASSROOM").expectedAttendees(200).build();
        Event event = Event.builder().id(15L).inquiry(inquiry).build();

        when(venueRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(room03));
        when(eventRepository.findById(15L)).thenReturn(Optional.of(event));

        assertThatThrownBy(() -> venueService.bookVenue(3L, 15L, date, date))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("LAYOUT_CAPACITY_EXCEEDED");
        verify(venueBookingRepository, never()).saveAll(any());
    }

    @Test
    void bookVenueRejectsBlackoutsAndCompetingActiveHolds() {
        LocalDate date = LocalDate.of(2027, 3, 15);
        Venue room03 = meetingRoom03();
        Inquiry inquiry = Inquiry.builder().id(6L).eventType("conference").tableSetup("BANQUET").expectedAttendees(200).build();
        Event event = Event.builder().id(16L).inquiry(inquiry).build();

        when(venueRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(room03));
        when(eventRepository.findById(16L)).thenReturn(Optional.of(event));
        when(unavailableDateRepository.existsByVenueIdAndUnavailableDateBetween(
                3L, date.minusDays(1), date.plusDays(1))).thenReturn(true);

        assertThatThrownBy(() -> venueService.bookVenue(3L, 16L, date, date))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("VENUE_UNAVAILABLE");

        when(unavailableDateRepository.existsByVenueIdAndUnavailableDateBetween(
                3L, date.minusDays(1), date.plusDays(1))).thenReturn(false);
        when(venueBookingRepository.findByVenueAndDateForUpdate(3L, date.minusDays(1)))
                .thenReturn(Optional.of(VenueBooking.builder()
                        .venue(room03)
                        .bookingDate(date.minusDays(1))
                        .status(VenueBooking.BookingStatus.HELD)
                        .heldBy("contract:999")
                        .expiresAt(LocalDateTime.now().plusDays(5))
                        .build()));

        assertThatThrownBy(() -> venueService.bookVenue(3L, 16L, date, date))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("VENUE_HELD");
        verify(venueBookingRepository, never()).saveAll(any());
    }

    @Test
    void bookVenueConvertsOwnContractHoldAndClearsHoldMetadata() {
        LocalDate date = LocalDate.of(2027, 3, 15);
        Venue room03 = meetingRoom03();
        Inquiry inquiry = Inquiry.builder().id(7L).eventType("conference").tableSetup("BANQUET").expectedAttendees(200).build();
        Event event = Event.builder().id(17L).inquiry(inquiry).build();

        VenueBooking setupHold = VenueBooking.builder()
                .venue(room03).bookingDate(date.minusDays(1))
                .status(VenueBooking.BookingStatus.HELD)
                .heldBy("contract:7").expiresAt(LocalDateTime.now().plusDays(4)).build();
        VenueBooking eventHold = VenueBooking.builder()
                .venue(room03).bookingDate(date)
                .status(VenueBooking.BookingStatus.HELD)
                .heldBy("contract:7").expiresAt(LocalDateTime.now().plusDays(4)).build();
        VenueBooking teardownHold = VenueBooking.builder()
                .venue(room03).bookingDate(date.plusDays(1))
                .status(VenueBooking.BookingStatus.HELD)
                .heldBy("contract:7").expiresAt(LocalDateTime.now().plusDays(4)).build();

        when(venueRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(room03));
        when(eventRepository.findById(17L)).thenReturn(Optional.of(event));
        when(venueBookingRepository.findByVenueAndDateForUpdate(3L, date.minusDays(1))).thenReturn(Optional.of(setupHold));
        when(venueBookingRepository.findByVenueAndDateForUpdate(3L, date)).thenReturn(Optional.of(eventHold));
        when(venueBookingRepository.findByVenueAndDateForUpdate(3L, date.plusDays(1))).thenReturn(Optional.of(teardownHold));
        when(venueBookingRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        List<VenueBooking> saved = venueService.bookVenue(3L, 17L, date, date);

        assertThat(saved).hasSize(3).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo(VenueBooking.BookingStatus.CONFIRMED);
            assertThat(row.getEvent()).isSameAs(event);
            assertThat(row.getHeldBy()).isNull();
            assertThat(row.getExpiresAt()).isNull();
        });
    }
}
