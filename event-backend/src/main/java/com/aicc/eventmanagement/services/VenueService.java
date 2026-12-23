package com.aicc.eventmanagement.services;
import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.Venue;
import com.aicc.eventmanagement.entities.VenueBooking;
import com.aicc.eventmanagement.entities.VenueUnavailableDate;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.payload.CreateVenueRequest;
import com.aicc.eventmanagement.payload.UpdateVenueRequest;
import com.aicc.eventmanagement.payload.VenueAvailabilityGridResponse;

import com.aicc.eventmanagement.payload.VenueBookingResponse;
import com.aicc.eventmanagement.payload.VenueFitResponse;
import com.aicc.eventmanagement.payload.VenueUnavailableDateRequest;

import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.VenueBookingRepository;
import com.aicc.eventmanagement.repositories.VenueRepository;
import com.aicc.eventmanagement.repositories.VenueUnavailableDateRepository;
import com.aicc.eventmanagement.util.VenueBookingWindow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;

import java.util.ArrayList;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Manages venues, checks date and capacity fit, and tracks holds, bookings, and blocked dates. */
@Service
@RequiredArgsConstructor
@Slf4j
public class VenueService {

    private final VenueRepository venueRepository;
    private final EventRepository eventRepository;
    private final VenueBookingRepository venueBookingRepository;
    private final VenueUnavailableDateRepository unavailableDateRepository;
    private final jakarta.persistence.EntityManager entityManager;

    /** Performs a fresh locking read after the venue lock to avoid stale repeatable-read state. */
    private java.util.Optional<VenueBooking> currentBookingForUpdate(Long venueId, LocalDate date) {
        // MySQL REPEATABLE READ must use a current locking read after waiting for the
        // venue lock. Refresh also replaces any older managed copy loaded by a preview.
        var row = venueBookingRepository.findByVenueAndDateForUpdate(venueId, date);
        row.ifPresent(booking -> entityManager.refresh(booking, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE));
        return row;
    }

    /**
     * How long a coordinator hold survives before it stops blocking the date.
     * A default is supplied so a missing property cannot break startup.
     */
    @Value("${app.venue.hold-expiry-hours:72}")
    private long holdExpiryHours;

    private static final int MAX_HOLD_DAYS = 30;

    // Statuses where an event no longer holds its venue.
    private static final List<EventStatus> DEAD_STATUSES = List.of(
            EventStatus.CANCELLED, EventStatus.PROPOSAL_REJECTED, EventStatus.CLOSED);

    /** Creates an active venue with validated seating capacities and booking buffers. */
    @Transactional
    public Venue create(CreateVenueRequest request) {
        String name = request.getName().trim();
        log.info("Creating venue: {}", name);
        if (venueRepository.existsByNameIgnoreCase(name)) {
            throw new BusinessException("A venue with this name already exists: " + name);
        }
        Venue venue = Venue.builder()
                .name(name)
                .description(request.getDescription())
                .resources(request.getResources())
                .capacity(request.getCapacity())
                .layoutCapacities(LayoutCapacity.validate(request.getLayoutCapacities(),request.getCapacity()))
                .location(request.getLocation())
                .hourlyRate(request.getHourlyRate())
                .setupBufferDays(request.getSetupBufferDays() != null ? request.getSetupBufferDays() : 1)
                .teardownBufferDays(request.getTeardownBufferDays() != null ? request.getTeardownBufferDays() : 1)
                .active(true)
                .build();
        return venueRepository.save(venue);
    }

    public Venue getById(Long id) {
        return venueRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Venue not found with id: " + id));
    }

    public List<Venue> getAll() {
        return venueRepository.findAll();
    }

    /** Updates venue configuration while preventing changes that conflict with future commitments. */
    @Transactional
    public Venue update(Long id, UpdateVenueRequest request) {
        log.info("Updating venue {}", id);
        Venue venue = getByIdForUpdate(id);

        if (request.getName() != null && request.getName().isBlank()) {
            throw new BusinessException("Venue name cannot be blank", "INVALID_VENUE_NAME");
        }
        if (request.getName() != null && !request.getName().trim().equalsIgnoreCase(venue.getName())) {
            String name = request.getName().trim();
            if (venueRepository.existsByNameIgnoreCase(name)) {
                throw new BusinessException("A venue with this name already exists: " + name);
            }
            venue.setName(name);
        }
        if (request.getCapacity() != null
                && (venue.getCapacity() == null || request.getCapacity() < venue.getCapacity())) {
            if (venueBookingRepository.existsFutureBookingExceedingCapacity(id, LocalDate.now(), request.getCapacity())) {
                throw new BusinessException(
                        "Capacity cannot be reduced below attendance for an upcoming confirmed booking",
                        "VENUE_CAPACITY_CONFLICT");
            }
        }
        boolean buffersChanged = (request.getSetupBufferDays() != null
                && request.getSetupBufferDays() != venue.getSetupBufferDays())
                || (request.getTeardownBufferDays() != null
                && request.getTeardownBufferDays() != venue.getTeardownBufferDays());
        if (buffersChanged && venueBookingRepository.existsByVenueIdAndBookingDateGreaterThanEqualAndStatus(
                id, LocalDate.now(), VenueBooking.BookingStatus.CONFIRMED)) {
            throw new BusinessException(
                    "Setup and teardown buffers cannot change while future confirmed bookings exist",
                    "VENUE_BUFFER_CONFLICT");
        }

        if (request.getDescription() != null) venue.setDescription(request.getDescription());
        if (request.getResources() != null) venue.setResources(request.getResources());
        if (request.getCapacity() != null) venue.setCapacity(request.getCapacity());
        if(request.getLayoutCapacities()!=null && !java.util.Objects.equals(request.getLayoutCapacities(),venue.getLayoutCapacities())) {
            if(venueBookingRepository.findByVenueId(id).stream().anyMatch(row->row.isActiveHold(LocalDateTime.now())
                ||(row.getStatus()==VenueBooking.BookingStatus.CONFIRMED&&!row.getBookingDate().isBefore(LocalDate.now()))))
                throw new BusinessException("Seating capacities cannot change while future bookings or active holds exist.","VENUE_CAPACITY_CONFLICT");
            venue.setLayoutCapacities(LayoutCapacity.validate(request.getLayoutCapacities(),venue.getCapacity()));
        }
        if (request.getLocation() != null) venue.setLocation(request.getLocation());
        if (request.getHourlyRate() != null) venue.setHourlyRate(request.getHourlyRate());
        if (request.getSetupBufferDays() != null) venue.setSetupBufferDays(request.getSetupBufferDays());
        if (request.getTeardownBufferDays() != null) venue.setTeardownBufferDays(request.getTeardownBufferDays());
        if (request.getActive() != null) venue.setActive(request.getActive());

        return venueRepository.save(venue);
    }

    /** Removes a venue only when it has no booking, event, or blackout history. */
    @Transactional
    public void delete(Long id) {
        log.info("Deleting venue {}", id);
        Venue venue = getByIdForUpdate(id);
        if (venueBookingRepository.existsByVenueId(id)
                || unavailableDateRepository.existsByVenueId(id)
                || eventRepository.existsByVenueId(id)) {
            throw new BusinessException(
                    "This venue has event or availability history. Deactivate it to keep those records intact.",
                    "VENUE_HAS_HISTORY");
        }
        venueRepository.delete(venue);
    }

    // --- Availability ---
    /** Rechecks just the selected room using the same buffered window as proposal search. */
    public void requireAvailableForProposal(Long venueId, LocalDate start, LocalDate end, Integer attendees,
                                            String eventType, String setup, Long inquiryId) {
        Venue venue = getById(venueId);
        LayoutCapacity.requireFit(venue, setup, attendees);
        String ownHold = inquiryId == null ? null : "contract:" + inquiryId;
        if (!venue.isActive() || filterAvailableVenues(List.of(venue), start, end, eventType, ownHold).isEmpty()) {
            throw new BusinessException(venue.getName() + " is unavailable for the full venue window. Choose another venue or adjust the dates.",
                    "PROPOSAL_VENUE_UNAVAILABLE");
        }
    }

    /** Finds proposal candidates while allowing the same inquiry's existing contract hold. */
    public List<Venue> getAvailableForProposal(LocalDate start, LocalDate end, Integer attendees, String type, String setup, Long inquiryId) {
        if (inquiryId == null) return getAvailableVenues(start, end, attendees, type, setup);
        validateAvailabilityRange(start, end, attendees);
        var candidates = venueRepository.findAll().stream().filter(Venue::isActive)
                .filter(venue -> fitsLayout(venue, setup, attendees)).toList();
        return filterAvailableVenues(candidates, start, end, type, "contract:" + inquiryId);
    }
    public List<Venue> getAvailableVenues(LocalDate start, LocalDate end, Integer attendees, String type, String setup) {
        return getAvailableVenues(start, end, attendees, type).stream()
                .filter(venue -> fitsLayout(venue, setup, attendees)).toList();
    }

    private static boolean fitsLayout(Venue venue, String setup, Integer attendees) {
        Integer seats = LayoutCapacity.capacity(venue, setup);
        return seats != null && (attendees == null || seats >= attendees);
    }

    /** Explains fit and blocking dates for each venue using the event's buffered booking window. */
    @Transactional(readOnly = true)
    public List<VenueFitResponse> explainVenueFit(LocalDate start, LocalDate end, Integer attendees,
            Long exclude, String type, String setup) {
        validateAvailabilityRange(start, end, attendees);
        return explainVenues(venueRepository.findAll(), start, end, attendees, exclude, type, setup, true);
    }

    public boolean isVenueAvailable(Long venueId, LocalDate date) {

        return isVenueAvailable(venueId, date, null);
    }

    public boolean isVenueAvailable(Long venueId, LocalDate date, Integer expectedAttendees) {
        return isVenueAvailable(venueId, date, date, expectedAttendees);
    }

    public boolean isVenueAvailable(Long venueId, LocalDate startDate, LocalDate endDate, Integer expectedAttendees) {
        Venue venue = getById(venueId);
        return isVenueAvailableForRange(venue, startDate, endDate, -1L, expectedAttendees, null);
    }

    public boolean isVenueAvailableForEvent(Long venueId, LocalDate startDate, LocalDate endDate, Long eventId) {
        Integer expectedAttendees = eventId == null ? null : eventRepository.findById(eventId)
                .map(event -> event.getInquiry() != null ? event.getInquiry().getExpectedAttendees() : null)
                .orElse(null);
        return isVenueAvailableForEvent(venueId, startDate, endDate, eventId, expectedAttendees);
    }

    public boolean isVenueAvailableForEvent(
            Long venueId, LocalDate startDate, LocalDate endDate, Long eventId, Integer expectedAttendees) {
        Venue venue = getById(venueId);
        String type = eventId == null ? null : eventRepository.findById(eventId)
                .map(Event::getInquiry).map(com.aicc.eventmanagement.entities.Inquiry::getEventType).orElse(null);
        return isVenueAvailableForRange(venue, startDate, endDate, eventId, expectedAttendees, type);
    }

    private boolean isVenueAvailableForRange(
            Venue venue, LocalDate startDate, LocalDate endDate, Long eventId, Integer expectedAttendees, String eventType) {
        if (startDate == null || (endDate != null && endDate.isBefore(startDate))) return false;
        if (!venue.isActive() || exceedsCapacity(venue, expectedAttendees)) return false;
        Long excludedEventId = eventId != null ? eventId : -1L;
        var window = bookingWindow(venue, eventType, startDate, endDate);
        LocalDate blockStart = window.from();
        LocalDate blockEnd = window.through();

        long blockingBookings = venueBookingRepository.countBlockingRowsForVenueExcludingEvent(
                venue.getId(), blockStart, blockEnd, excludedEventId, LocalDateTime.now());
        if (blockingBookings > 0) return false;

        if (unavailableDateRepository.existsByVenueIdAndUnavailableDateBetween(
                venue.getId(), blockStart, blockEnd)) {
            return false;
        }

        return eventRepository.countVenueEventsInRangeExcludingEvent(
                venue.getId(), blockStart, blockEnd, DEAD_STATUSES, excludedEventId) == 0;
    }

    /** Replaces an event's venue rows within the same transaction as its new reservation. */
    @Transactional
    public List<VenueBooking> rescheduleVenueBookingsForEvent(
            Long venueId, Long eventId, LocalDate startDate, LocalDate endDate) {
        cancelVenueBookingsForEvent(eventId);
        return bookVenue(venueId, eventId, startDate, endDate);
    }

    public List<Venue> getAvailableVenues(LocalDate date) {
        return getAvailableVenues(date, null);
    }

    public List<Venue> getAvailableVenues(LocalDate date, Integer expectedAttendees) {
        return getAvailableVenues(date, date, expectedAttendees);
    }

    public List<Venue> getAvailableVenues(LocalDate startDate, LocalDate endDate, Integer expectedAttendees) {
        return getAvailableVenues(startDate, endDate, expectedAttendees, null);
    }

    public List<Venue> getAvailableVenues(LocalDate startDate, LocalDate endDate, Integer expectedAttendees, String eventType) {
        validateAvailabilityRange(startDate, endDate, expectedAttendees);
        var candidates = venueRepository.findAll().stream()
                .filter(Venue::isActive)
                .filter(v -> !exceedsCapacity(v, expectedAttendees))
                .toList();
        return filterAvailableVenues(candidates, startDate, endDate, eventType, null);
    }

    private List<Venue> filterAvailableVenues(List<Venue> candidates, LocalDate start, LocalDate end,
                                             String eventType, String allowedHoldOwner) {
        if (candidates.isEmpty()) return List.of();
        var range = loadVenueRange(candidates, start, end, eventType);
        return candidates.stream()
                .filter(venue -> !range.conflicts(venue.getId(), -1L, allowedHoldOwner).blocked())
                .toList();
    }

    private static void validateAvailabilityRange(LocalDate startDate, LocalDate endDate, Integer expectedAttendees) {
        if (startDate == null || (endDate != null && endDate.isBefore(startDate))) {
            throw new BusinessException("End date cannot be before start date", "INVALID_DATE_RANGE");
        }
        if (expectedAttendees != null && expectedAttendees < 1) {
            throw new BusinessException("Attendee count must be at least one", "INVALID_ATTENDEE_COUNT");
        }
    }

    public record DayAvailability(LocalDate date, boolean available, boolean held) {}

    private static VenueBookingWindow bookingWindow(
            Venue venue, String eventType, LocalDate start, LocalDate end) {
        return VenueBookingWindow.forEvent(eventType, start, end,
                venue.getSetupBufferDays(), venue.getTeardownBufferDays());
    }

    /** Returns day-by-day availability after considering setup and teardown buffers. */
    @Transactional(readOnly = true)
    public List<DayAvailability> getAvailabilityCalendar(LocalDate start, LocalDate end, Integer attendees, String eventType) {
        return loadAvailabilityCalendar(start, end, attendees, eventType, venue -> true);
    }

    /** Builds a venue-by-day grid from bulk-loaded bookings and legacy event reservations. */
    @Transactional(readOnly = true)
    public List<DayAvailability> getAvailabilityCalendar(LocalDate start, LocalDate end, Integer attendees,
                                                        String eventType, String setup, Long venueId) {
        return loadAvailabilityCalendar(start, end, attendees, eventType,
                venue -> (venueId == null || venueId.equals(venue.getId())) && fitsLayout(venue, setup, attendees));
    }

    private List<DayAvailability> loadAvailabilityCalendar(LocalDate start, LocalDate end, Integer attendees,
                                                           String eventType, Predicate<Venue> layoutFits) {
        if (end.isBefore(start) || end.isAfter(start.plusDays(30))) {
            throw new BusinessException("Choose a calendar range of up to 31 days", "INVALID_DATE_RANGE");
        }
        if (attendees != null && attendees < 1) {
            throw new BusinessException("Attendee count must be at least one", "INVALID_ATTENDEE_COUNT");
        }
        LocalDate today = LocalDate.now();
        LocalDate first = start.isAfter(today) ? start : today.plusDays(1);
        if (first.isAfter(end)) return List.of();

        List<Venue> candidates = venueRepository.findAll().stream()
                .filter(Venue::isActive)
                .filter(venue -> !exceedsCapacity(venue, attendees))
                .filter(layoutFits)
                .toList();
        if (candidates.isEmpty()) {
            return first.datesUntil(end.plusDays(1)).map(date -> new DayAvailability(date, false, false)).toList();
        }

        // Include the setup and teardown days that fall outside the displayed month.
        LocalDate from = first;
        LocalDate through = end;
        for (Venue venue : candidates) {
            LocalDate firstOccupied = bookingWindow(venue, eventType, first, first).from();
            LocalDate lastOccupied = bookingWindow(venue, eventType, end, end).through();
            if (firstOccupied.isBefore(from)) from = firstOccupied;
            if (lastOccupied.isAfter(through)) through = lastOccupied;
        }
        Map<Long, NavigableSet<LocalDate>> blocked = new HashMap<>();
        Map<Long, NavigableSet<LocalDate>> held = new HashMap<>();
        for (VenueBooking booking : venueBookingRepository.findBlockingRowsInRange(from, through, LocalDateTime.now())) {
            var dates = booking.getStatus() == VenueBooking.BookingStatus.HELD ? held : blocked;
            addBlockedDate(dates, booking.getVenue().getId(), booking.getBookingDate());
        }
        for (VenueUnavailableDate blackout : unavailableDateRepository.findCalendarBlackouts(from, through)) {
            addBlockedDate(blocked, blackout.getVenue().getId(), blackout.getUnavailableDate());
        }
        // Retain the older availability rule for events without a corresponding venue booking row.
        for (Event event : eventRepository.findVenueBookedEventsInRange(from, through, DEAD_STATUSES)) {
            addBlockedDate(blocked, event.getVenueId(), event.getInquiry().getEventDate());
        }

        return first.datesUntil(end.plusDays(1))
                .map(date -> {
                    boolean hasHold = false;
                    for (Venue venue : candidates) {
                        var window = bookingWindow(venue, eventType, date, date);
                        boolean venueHeld = overlapsWindow(held.get(venue.getId()), window);
                        hasHold |= venueHeld;
                        if (!venueHeld && !overlapsWindow(blocked.get(venue.getId()), window)) {
                            return new DayAvailability(date, true, false);
                        }
                    }
                    return new DayAvailability(date, false, hasHold);
                })
                .toList();
    }

    private static boolean overlapsWindow(NavigableSet<LocalDate> dates, VenueBookingWindow window) {
        LocalDate conflict = dates == null ? null : dates.ceiling(window.from());
        return conflict != null && !conflict.isAfter(window.through());
    }

    private static void addBlockedDate(Map<Long, NavigableSet<LocalDate>> blocked, Long venueId, LocalDate date) {
        blocked.computeIfAbsent(venueId, id -> new TreeSet<>()).add(date);
    }

    /**

     * Evaluates every configured venue and explains the capacity and calendar
     * checks used for this event. The current event is excluded from conflict
     * counts so its own confirmed booking does not make its venue look blocked.
     */
    @Transactional(readOnly = true)
    public List<VenueFitResponse> explainVenueFit(
            LocalDate startDate, LocalDate endDate, Integer expectedAttendees, Long excludedEventId) {
        String eventType = excludedEventId == null ? null : eventRepository.findById(excludedEventId)
                .map(Event::getInquiry)
                .map(com.aicc.eventmanagement.entities.Inquiry::getEventType)
                .orElse(null);
        return explainVenueFit(startDate, endDate, expectedAttendees, excludedEventId, eventType);
    }

    @Transactional(readOnly = true)
    public List<VenueFitResponse> explainVenueFit(
            LocalDate startDate, LocalDate endDate, Integer expectedAttendees, Long excludedEventId, String eventType) {
        validateAvailabilityRange(startDate, endDate, expectedAttendees);
        return explainVenues(venueRepository.findAll(), startDate, endDate, expectedAttendees,
                excludedEventId, eventType, null, false);
    }

    @Transactional(readOnly = true)
    public Optional<VenueFitResponse> explainSingleVenueFit(
            Long venueId, LocalDate start, LocalDate end, Integer attendees, String eventType) {
        return explainSingleVenueFit(venueId, start, end, attendees, eventType, null);
    }

    @Transactional(readOnly = true)
    public Optional<VenueFitResponse> explainSingleVenueFit(
            Long venueId, LocalDate start, LocalDate end, Integer attendees, String eventType, String setup) {
        validateAvailabilityRange(start, end, attendees);
        boolean checkLayout = setup != null && !setup.isBlank() && !"UNDECIDED".equals(setup);
        return venueRepository.findById(venueId).map(venue ->
                explainVenues(List.of(venue), start, end, attendees, null, eventType, setup, checkLayout).get(0));
    }

    private List<VenueFitResponse> explainVenues(List<Venue> venues, LocalDate start, LocalDate end,
            Integer attendees, Long excludedEventId, String eventType, String setup, boolean checkLayout) {
        if (venues.isEmpty()) return List.of();
        long eventIdToExclude = excludedEventId != null ? excludedEventId : -1L;
        var range = loadVenueRange(venues, start, end, eventType);
        return venues.stream()
                .map(venue -> explainVenue(venue, range.windows().get(venue.getId()), attendees,
                        range.conflicts(venue.getId(), eventIdToExclude, null), setup, checkLayout))
                .toList();
    }

    private VenueRange loadVenueRange(List<Venue> venues, LocalDate start, LocalDate end, String eventType) {
        Map<Long, VenueBookingWindow> windows = new HashMap<>();
        LocalDate from = start;
        LocalDate through = end == null ? start : end;
        for (Venue venue : venues) {
            var window = bookingWindow(venue, eventType, start, end);
            windows.put(venue.getId(), window);
            if (window.from().isBefore(from)) from = window.from();
            if (window.through().isAfter(through)) through = window.through();
        }
        var bookings = venueBookingRepository.findBlockingRowsInRange(from, through, LocalDateTime.now()).stream()
                .collect(Collectors.groupingBy(booking -> booking.getVenue().getId()));
        var blackouts = unavailableDateRepository.findCalendarBlackouts(from, through).stream()
                .collect(Collectors.groupingBy(blackout -> blackout.getVenue().getId()));
        var events = eventRepository.findVenueEventsOverlapping(from, through, DEAD_STATUSES).stream()
                .collect(Collectors.groupingBy(Event::getVenueId));
        return new VenueRange(windows, bookings, blackouts, events);
    }

    private record VenueConflicts(boolean hold, boolean blackout, boolean confirmedBooking, boolean activeEvent) {
        boolean blocked() {
            return hold || blackout || confirmedBooking || activeEvent;
        }
    }

    private record VenueRange(Map<Long, VenueBookingWindow> windows, Map<Long, List<VenueBooking>> bookings,
            Map<Long, List<VenueUnavailableDate>> blackouts, Map<Long, List<Event>> events) {
        VenueConflicts conflicts(Long venueId, long excludeEventId, String allowedHoldOwner) {
            var window = windows.get(venueId);
            var relevantBookings = bookings.getOrDefault(venueId, List.of()).stream()
                    .filter(booking -> contains(window, booking.getBookingDate())).toList();
            boolean held = relevantBookings.stream().anyMatch(booking -> booking.getStatus() == VenueBooking.BookingStatus.HELD
                    && (allowedHoldOwner == null || !allowedHoldOwner.equals(booking.getHeldBy())));
            boolean confirmed = relevantBookings.stream().anyMatch(booking -> booking.getStatus() == VenueBooking.BookingStatus.CONFIRMED
                    && (booking.getEvent() == null || booking.getEvent().getId() != excludeEventId));
            boolean blackout = blackouts.getOrDefault(venueId, List.of()).stream()
                    .anyMatch(row -> contains(window, row.getUnavailableDate()));
            boolean activeEvent = events.getOrDefault(venueId, List.of()).stream()
                    .anyMatch(event -> {
                        var inquiry = event.getInquiry();
                        LocalDate start = inquiry.getEventDate();
                        LocalDate end = inquiry.getEndDate() == null ? start : inquiry.getEndDate();
                        return event.getId() != excludeEventId && !start.isAfter(window.through()) && !end.isBefore(window.from());
                    });
            return new VenueConflicts(held, blackout, confirmed, activeEvent);
        }

        private static boolean contains(VenueBookingWindow window, LocalDate date) {
            return !date.isBefore(window.from()) && !date.isAfter(window.through());
        }
    }

    private VenueFitResponse explainVenue(Venue venue, VenueBookingWindow window, Integer expectedAttendees,
                                         VenueConflicts conflicts, String setup, boolean checkLayout) {
        LocalDate blockedFrom = window.from();
        LocalDate blockedThrough = window.through();
        List<String> explanation = new ArrayList<>();
        List<String> blockers = new ArrayList<>();

        if (conflicts.hold()) blockers.add("A live venue hold protects dates within the required booking window.");

        if (venue.isActive()) {
            explanation.add("Venue is active.");
        } else {
            blockers.add("Venue is inactive and cannot be booked.");
        }

        if (expectedAttendees == null) {
            explanation.add("No attendee count was supplied, so capacity was not checked.");
        } else if (exceedsCapacity(venue, expectedAttendees)) {
            blockers.add("Capacity " + venue.getCapacity() + " is below "
                    + expectedAttendees + " expected attendees.");
        } else if (venue.getCapacity() == null) {
            explanation.add("No capacity limit is configured.");
        } else {
            explanation.add("Capacity fits " + expectedAttendees + " expected attendees.");
        }

        if (conflicts.blackout()) {
            blockers.add("An administrator-blocked date overlaps the setup, event, or teardown window.");
        } else {
            explanation.add("No administrator-blocked date overlaps " + blockedFrom + " through " + blockedThrough + ".");
        }

        if (conflicts.confirmedBooking()) {
            blockers.add("Another confirmed venue booking overlaps the setup, event, or teardown window.");
        }

        if (conflicts.activeEvent()) {
            blockers.add("Another active event uses this venue during the setup, event, or teardown window.");
        }

        explanation.addAll(blockers);
        Integer capacity = venue.getCapacity();
        if (checkLayout) {
            capacity = LayoutCapacity.capacity(venue, setup);
            if (capacity == null) blockers.add("Capacity for " + setup + " setup needs confirmation.");
            else if (expectedAttendees != null && capacity < expectedAttendees) {
                blockers.add("Seats " + capacity + " in " + setup + " setup; " + expectedAttendees + " requested.");
            }
        }
        return new VenueFitResponse(venue.getId(), venue.getName(), venue.getLocation(),
                capacity, venue.isActive(), blockers.isEmpty(), conflicts.hold(), blockedFrom, blockedThrough,
                List.copyOf(explanation), List.copyOf(blockers));
    }

    /**
     * Books a venue for an event on a specific date range with setup/teardown buffers.
     * Uses database-level unique constraint (uq_venue_date) to prevent double-booking.

     */
    /**
     * The coordinator grid: every active venue against the next N days.
     *
     * Built from two bulk queries rather than one per cell. With 20 venues over 30
     * days that is the difference between 2 queries and 600.
     */
    @Transactional(readOnly = true)
    public VenueAvailabilityGridResponse getAvailabilityGrid(int daysAhead) {
        if (daysAhead < 1 || daysAhead > 90) {
            throw new BusinessException("daysAhead must be between 1 and 90");
        }

        LocalDate startDate = LocalDate.now();
        LocalDate endDate = startDate.plusDays(daysAhead - 1L);
        LocalDateTime now = LocalDateTime.now();

        List<Venue> venues = venueRepository.findAll().stream()
                .filter(Venue::isActive)
                .sorted((a, b) -> a.getName().compareToIgnoreCase(b.getName()))
                .toList();

        // Key is venueId + date, because the unique constraint guarantees one row per pair.
        Map<String, VenueBooking> bookingIndex = new HashMap<>();
        for (VenueBooking vb : venueBookingRepository.findBlockingRowsInRange(startDate, endDate, now)) {
            bookingIndex.put(cellKey(vb.getVenue().getId(), vb.getBookingDate()), vb);
        }

        // Legacy path: events that carry a venueId without a venue_bookings row.
        Map<String, Event> legacyIndex = new HashMap<>();
        for (Event e : eventRepository.findVenueBookedEventsInRange(startDate, endDate, DEAD_STATUSES)) {
            legacyIndex.put(cellKey(e.getVenueId(), e.getInquiry().getEventDate()), e);
        }

        List<VenueAvailabilityGridResponse.VenueRow> rows = new ArrayList<>();
        for (Venue venue : venues) {
            List<VenueAvailabilityGridResponse.DayCell> days = new ArrayList<>();
            for (int i = 0; i < daysAhead; i++) {
                LocalDate date = startDate.plusDays(i);
                days.add(buildCell(venue.getId(), date, bookingIndex, legacyIndex, now));
            }
            rows.add(VenueAvailabilityGridResponse.VenueRow.builder()
                    .venueId(venue.getId())
                    .name(venue.getName())
                    .location(venue.getLocation())
                    .capacity(venue.getCapacity())
                    .days(days)
                    .build());
        }

        return VenueAvailabilityGridResponse.builder()
                .startDate(startDate)
                .endDate(endDate)
                .venues(rows)
                .build();
    }

    private VenueAvailabilityGridResponse.DayCell buildCell(
            Long venueId,
            LocalDate date,
            Map<String, VenueBooking> bookingIndex,
            Map<String, Event> legacyIndex,
            LocalDateTime now) {

        String key = cellKey(venueId, date);

        VenueBooking vb = bookingIndex.get(key);
        if (vb != null) {
            if (vb.isActiveHold(now)) {
                return VenueAvailabilityGridResponse.DayCell.builder()
                        .date(date)
                        .status("HELD")
                        .bookingId(vb.getId())
                        .heldBy(vb.getHeldBy())
                        .expiresAt(vb.getExpiresAt())
                        .build();
            }
            if (vb.getStatus() == VenueBooking.BookingStatus.CONFIRMED) {
                Event event = vb.getEvent();
                return VenueAvailabilityGridResponse.DayCell.builder()
                        .date(date)
                        .status("BOOKED")
                        .bookingId(vb.getId())
                        .eventName(event != null ? event.getName() : "Booked")
                        .eventId(event != null ? event.getId() : null)
                        .build();
            }
        }

        Event legacy = legacyIndex.get(key);
        if (legacy != null) {
            return VenueAvailabilityGridResponse.DayCell.builder()
                    .date(date)
                    .status("BOOKED")
                    .eventName(legacy.getName())
                    .eventId(legacy.getId())
                    .build();
        }

        return VenueAvailabilityGridResponse.DayCell.builder()
                .date(date)
                .status("FREE")
                .build();
    }

    private String cellKey(Long venueId, LocalDate date) {
        return venueId + "|" + date;
    }

    // --- Holds ---

    /**
     * Places a hold across consecutive dates starting at startDate.
     *
     * All or nothing: if any date in the span is unavailable the whole call fails and
     * nothing is written, so a coordinator never ends up with a partial hold they
     * didn't ask for.
     */
    /** Creates a temporary coordinator hold across each date in the requested interval. */
    @Transactional
    public List<VenueBooking> holdVenue(Long venueId, LocalDate startDate, int days, String heldBy) {
        return holdVenue(venueId, startDate, days, heldBy, null);
    }

    private List<VenueBooking> holdVenue(Long venueId, LocalDate startDate, int days, String heldBy,
                                        LocalDateTime deadline) {
        if (days < 1 || days > MAX_HOLD_DAYS) {
            throw new BusinessException("A hold must cover between 1 and " + MAX_HOLD_DAYS + " days");
        }

        LocalDate today = LocalDate.now();
        if (startDate.isBefore(today)) {
            throw new BusinessException("Cannot hold a date in the past: " + startDate);
        }

        Venue venue = getByIdForUpdate(venueId);
        if (!venue.isActive()) {
            throw new BusinessException("Venue is not active: " + venue.getName());
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiresAt = deadline == null ? now.plusHours(holdExpiryHours) : deadline;
        LocalDate lastDate = startDate.plusDays(days - 1L);
        if (deadline != null && unavailableDateRepository.existsByVenueIdAndUnavailableDateBetween(venueId, startDate, lastDate)) {
            throw new BusinessException("The venue is blocked during the requested booking window.", "VENUE_UNAVAILABLE");
        }
        if (eventRepository.countVenueEventsInRangeExcludingEvent(venueId, startDate, lastDate, DEAD_STATUSES, -1L) > 0) {
            throw new BusinessException("The venue already has an event during the requested hold.", "VENUE_CONFLICT");
        }
        List<VenueBooking> result = new ArrayList<>();

        for (int i = 0; i < days; i++) {
            LocalDate date = startDate.plusDays(i);

            VenueBooking existing = currentBookingForUpdate(venueId, date).orElse(null);

            if (existing != null) {
                if (existing.getStatus() == VenueBooking.BookingStatus.CONFIRMED) {
                    throw new BusinessException(
                            String.format("Venue %s is already booked on %s", venue.getName(), date),
                            "VENUE_CONFLICT");
                }
                if (existing.isActiveHold(now)) {
                    throw new BusinessException(
                            String.format("Venue %s is already held on %s by %s until %s",
                                    venue.getName(), date, existing.getHeldBy(), existing.getExpiresAt()),
                            "VENUE_HELD");
                }
                // Cancelled or expired: recycle the row rather than insert and trip uq_venue_date.
                existing.setStatus(VenueBooking.BookingStatus.HELD);
                existing.setEvent(null);
                existing.setExpiresAt(expiresAt);
                existing.setHeldBy(heldBy);
                result.add(venueBookingRepository.save(existing));
                continue;
            }

            try {
                VenueBooking hold = VenueBooking.builder()
                        .venue(venue)
                        .event(null)
                        .bookingDate(date)
                        .status(VenueBooking.BookingStatus.HELD)
                        .expiresAt(expiresAt)
                        .heldBy(heldBy)
                        .build();
                // saveAndFlush so a concurrent insert surfaces here, not at commit.
                result.add(venueBookingRepository.saveAndFlush(hold));
            } catch (DataIntegrityViolationException e) {
                log.warn("Hold conflict: venue {} on {}", venueId, date);
                throw new BusinessException(
                        String.format("Venue %s was just taken on %s", venue.getName(), date),
                        "VENUE_CONFLICT");
            }
        }

        log.info("{} held venue {} for {} day(s) from {}", heldBy, venueId, days, startDate);
        return result;
    }

    /** Releases one held date. Confirmed bookings are not touched by this path. */
    /** Releases a temporary hold by its booking identifier. */
    @Transactional
    public void releaseHold(Long bookingId) {
        VenueBooking booking = venueBookingRepository.findById(bookingId)
                .orElseThrow(() -> new EntityNotFoundException("VenueBooking", bookingId));

        if (booking.getStatus() != VenueBooking.BookingStatus.HELD) {
            throw new BusinessException(
                    "Booking " + bookingId + " is not a hold, it is " + booking.getStatus(),
                    "NOT_A_HOLD");
        }

        Long venueId = booking.getVenue().getId();
        LocalDate date = booking.getBookingDate();
        requireReleasableHold(booking);
        venueBookingRepository.delete(booking);
        log.info("Released hold {} on venue {} for {}", bookingId, venueId, date);
    }


    /** Books every date in the event's buffered venue window, relying on database uniqueness to prevent overlap. */
    @Transactional
    public List<VenueBooking> bookVenue(Long venueId, Long eventId, LocalDate startDate, LocalDate endDate) {
        Venue venue = getByIdForUpdate(venueId);
        if (!venue.isActive()) {
            throw new BusinessException("Inactive venues cannot be booked", "VENUE_INACTIVE");
        }
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new EntityNotFoundException("Event", eventId));


        Integer expectedAttendees = event.getInquiry() != null
                ? event.getInquiry().getExpectedAttendees() : null;
        if (event.getInquiry() != null) LayoutCapacity.requireFit(venue, event.getInquiry().getTableSetup(), expectedAttendees);
        if (exceedsCapacity(venue, expectedAttendees)) {
            throw new BusinessException(
                    String.format("Venue capacity is %d, but this event expects %d attendees.",
                            venue.getCapacity(), expectedAttendees),
                    "VENUE_CAPACITY_EXCEEDED");
        }

        if (startDate == null) {
            throw new BusinessException("Start date is required", "INVALID_DATE_RANGE");
        }

        // 1. Validation: endDate cannot be before startDate
        LocalDate actualEndDate = (endDate != null) ? endDate : startDate;
        if (actualEndDate.isBefore(startDate)) {
            throw new BusinessException("End date cannot be before start date", "INVALID_DATE_RANGE");
        }

        // 2. Calculate the full blocked range including buffers
        String eventType = event.getInquiry() == null ? null : event.getInquiry().getEventType();
        var window = bookingWindow(venue, eventType, startDate, actualEndDate);
        LocalDate blockStart = window.from();
        LocalDate blockEnd = window.through();

        if (unavailableDateRepository.existsByVenueIdAndUnavailableDateBetween(venueId, blockStart, blockEnd)) {
            throw new BusinessException("Venue is unavailable during the event setup or booking period.",
                    "VENUE_UNAVAILABLE");
        }

        // 3. Check availability for the ENTIRE block using a single efficient query
        long conflicts = venueBookingRepository.countConfirmedBookingsInRange(venueId, blockStart, blockEnd);
        long legacyConflicts = eventRepository.countVenueEventsInRangeExcludingEvent(
                venueId, blockStart, blockEnd, DEAD_STATUSES, eventId);
        if (conflicts > 0 || legacyConflicts > 0) {
            throw new BusinessException(
                String.format("Venue %s is already booked on one or more days between %s and %s (including setup/teardown).",
                venue.getName(), blockStart, blockEnd),
                "VENUE_CONFLICT");
        }

        // 4. Insert a booking row for EVERY day in the block
        List<VenueBooking> bookings = new ArrayList<>();
        LocalDate insertDate = blockStart;
        while (!insertDate.isAfter(blockEnd)) {
            LocalDate bookingDate = insertDate;
            VenueBooking booking = currentBookingForUpdate(venueId, bookingDate)
                    .map(existing -> {
                        if (existing.getStatus() == VenueBooking.BookingStatus.CONFIRMED) {
                            throw new BusinessException("Venue is already booked on " + bookingDate, "VENUE_CONFLICT");
                        }
                        if (existing.isActiveHold(LocalDateTime.now()) && !java.util.Objects.equals(
                                existing.getHeldBy(), event.getInquiry() == null ? null : "contract:" + event.getInquiry().getId()))
                            throw new BusinessException("The venue is held for another booking on " + bookingDate, "VENUE_HELD");
                        existing.setEvent(event);
                        existing.setStatus(VenueBooking.BookingStatus.CONFIRMED);
                        existing.setHeldBy(null);
                        existing.setExpiresAt(null);
                        return existing;
                    })
                    .orElseGet(() -> VenueBooking.builder()
                            .venue(venue)
                            .event(event)
                            .bookingDate(bookingDate)
                            .status(VenueBooking.BookingStatus.CONFIRMED)
                            .build());
            bookings.add(booking);
            insertDate = insertDate.plusDays(1);
        }

        try {
            return venueBookingRepository.saveAll(bookings);
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException("Concurrent booking detected.", "VENUE_CONFLICT");

        }
    }

    /** Holds the signed contract's buffered dates through its payment deadline. */
    @Transactional
    public void holdForContract(Long inquiryId, Long venueId, LocalDate from, LocalDate through, java.time.Instant deadline) {
        int days = Math.toIntExact(java.time.temporal.ChronoUnit.DAYS.between(from, through) + 1);
        var expiry = java.time.LocalDateTime.ofInstant(deadline, java.time.ZoneId.systemDefault());
        holdVenue(venueId, from, days, "contract:" + inquiryId, expiry);
    }

    public boolean hasContractHold(Long inquiryId, Long venueId, LocalDate from, LocalDate through) {
        String holdOwner = "contract:" + inquiryId;
        return venueBookingRepository.findActiveHoldOwners(venueId, from, through, LocalDateTime.now()).stream()
                .filter(holdOwner::equals)
                .count() == java.time.temporal.ChronoUnit.DAYS.between(from, through) + 1;
    }

    /** Releases an inquiry's unverified contract holds when its proposal terms change. */
    @Transactional
    public void releaseContractHolds(Long inquiryId) {
        var rows = venueBookingRepository.findAll().stream().filter(row -> ("contract:" + inquiryId).equals(row.getHeldBy())
                && row.getStatus() == VenueBooking.BookingStatus.HELD).toList();
        for (var row : rows) { getByIdForUpdate(row.getVenue().getId()); row.setStatus(VenueBooking.BookingStatus.CANCELLED); }
        venueBookingRepository.saveAll(rows);
    }

    /** Cancels one reservation row without deleting its booking history. */
    @Transactional
    public void cancelVenueBooking(Long bookingId) {
        VenueBooking booking = venueBookingRepository.findById(bookingId)
                .orElseThrow(() -> new EntityNotFoundException("VenueBooking", bookingId));
        requireReleasableHold(booking);

        booking.setStatus(VenueBooking.BookingStatus.CANCELLED);
        venueBookingRepository.save(booking);
        log.info("Cancelled venue booking {}", bookingId);
    }


    /** Cancels all venue booking rows belonging to an event. */
    @Transactional
    public void cancelVenueBookingsForEvent(Long eventId) {
        List<VenueBooking> bookings = venueBookingRepository.findByEventId(eventId);
        for (VenueBooking booking : bookings) {
            booking.setStatus(VenueBooking.BookingStatus.CANCELLED);
        }
        venueBookingRepository.saveAll(bookings);
        log.info("Cancelled {} venue bookings for event {}", bookings.size(), eventId);
    }

    private void requireReleasableHold(VenueBooking booking) {
        if (booking.isActiveHold(LocalDateTime.now()) && booking.getHeldBy() != null && booking.getHeldBy().startsWith("contract:"))
            throw new BusinessException("This signed contract protects the venue until the payment deadline.", "CONTRACT_HOLD_PROTECTED");
    }


    /** Lists booking history for a venue. */
    @Transactional(readOnly = true)
    public List<VenueBookingResponse> getVenueBookings(Long venueId) {
        getById(venueId); // 404 if the venue doesn't exist
        List<VenueBooking> bookings = venueBookingRepository.findByVenueId(venueId);
        return bookings.stream()
                .map(VenueBookingResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<VenueUnavailableDate> getUnavailableDates(Long venueId) {
        getById(venueId);
        return unavailableDateRepository.findByVenueIdOrderByUnavailableDateAsc(venueId);
    }

    /** Adds an administrator blackout date unless it conflicts with a protected booking. */
    @Transactional
    public VenueUnavailableDate addUnavailableDate(Long venueId, VenueUnavailableDateRequest request) {
        Venue venue = getByIdForUpdate(venueId);
        LocalDate date = request.getDate();
        if (date == null) {
            throw new BusinessException("Unavailable date is required", "INVALID_DATE");
        }
        if (date.isBefore(LocalDate.now())) {
            throw new BusinessException("Unavailable dates must be today or in the future", "INVALID_DATE");
        }
        if (unavailableDateRepository.existsByVenueIdAndUnavailableDate(venueId, date)) {
            throw new BusinessException("This date is already marked unavailable", "DATE_ALREADY_BLOCKED");
        }
        boolean hasConfirmedBooking = venueBookingRepository.countConfirmedBookingsInRange(venueId, date, date) > 0;
        boolean hasLegacyEvent = eventRepository.countVenueEventsInRangeExcludingEvent(
                venueId, date, date, DEAD_STATUSES, -1L) > 0;
        if (hasConfirmedBooking || hasLegacyEvent) {
            throw new BusinessException("A booked event already uses this venue on that date", "VENUE_CONFLICT");
        }

        return unavailableDateRepository.save(VenueUnavailableDate.builder()
                .venue(venue)
                .unavailableDate(date)
                .reason(request.getReason() == null || request.getReason().isBlank()
                        ? null : request.getReason().trim())
                .build());
    }

    /** Removes a blackout date belonging to the specified venue. */
    @Transactional
    public void removeUnavailableDate(Long venueId, Long unavailableDateId) {
        VenueUnavailableDate blockedDate = unavailableDateRepository.findByIdAndVenueId(unavailableDateId, venueId)
                .orElseThrow(() -> new EntityNotFoundException("Unavailable date not found for venue", unavailableDateId));
        unavailableDateRepository.delete(blockedDate);
    }

    private boolean exceedsCapacity(Venue venue, Integer expectedAttendees) {
        return venue.getCapacity() != null && expectedAttendees != null
                && expectedAttendees > venue.getCapacity();
    }

    Venue getByIdForUpdate(Long id) {
        return venueRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new EntityNotFoundException("Venue not found with id: " + id));
    }
}
