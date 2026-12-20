package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Event;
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
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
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
        when(venueBookingRepository.countConfirmedBookingsInRangeExcludingEvent(
                7L, date, date, -1L)).thenReturn(1L);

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
}
