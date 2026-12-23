package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.VendorAssignment;
import com.aicc.eventmanagement.entities.Checklist;
import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.entities.VendorAssignment;
import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.enums.VendorAssignmentStatus;
import com.aicc.eventmanagement.events.WorkflowTransitionEvent;
import com.aicc.eventmanagement.exceptions.BusinessException;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.payload.EventReadinessResponse;
import com.aicc.eventmanagement.payload.EventResponse;
import com.aicc.eventmanagement.payload.UpdateEventRequest;
import com.aicc.eventmanagement.repositories.EventRepository;
import com.aicc.eventmanagement.repositories.InquiryRepository;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import com.aicc.eventmanagement.services.VenueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Coordinates event creation, lifecycle transitions, scheduling, and readiness views. */
@Service
@RequiredArgsConstructor
@Slf4j
public class EventService {

    private final EventRepository eventRepository;
    private final InquiryRepository inquiryRepository;
    private final UserRepository userRepository;
    private final VendorRepository vendorRepository;
    private final VendorAssignmentRepository assignmentRepository;
    private final VendorService vendorService;
    private final WorkflowEngine workflowEngine;
    private final ApplicationEventPublisher eventPublisher;
    private final VenueService venueService;
    private final ChecklistService checklistService;
    private final NotificationService notifications;
    private final com.aicc.eventmanagement.repositories.AppNotificationRepository notificationRecords;
    private final AgreementAmendmentService amendments;

    /** Starts a direct event in the workflow and sources vendors within the same transaction. */
    @Transactional
    public Event createEvent(Event event) {
        log.info("Creating event: {}", event.getName());

        if (event.getInquiry() != null) {
            throw new BusinessException("Use the signed contract and verified receipt to book an inquiry.",
                    "BOOKING_AGREEMENT_REQUIRED");
        }

        // A direct create cannot inject a later workflow state.
        workflowEngine.startEvent(event);

        Event saved = eventRepository.save(event);

        // AUTO-ASSIGN VENDORS AFTER EVENT CREATION
        // Do NOT catch and swallow failures here: autoAssignForEvent joins this
        // transaction, so catching a RuntimeException and continuing would leave the
        // tx marked rollback-only and surface later as UnexpectedRollbackException.
        // Let it propagate so creation fails cleanly instead of committing half-state.
        vendorService.autoAssignForEvent(saved);
        log.info("Auto-assignment triggered for event {}", saved.getId());

        return saved;
    }

    public Event getEventById(Long id) {
        log.info("Fetching event with id: {}", id);
        return eventRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Event", id));
    }

    @Transactional(readOnly = true)
    public EventResponse getEventResponseById(Long id) {
        return EventResponse.from(getEventById(id));
    }

    @Transactional(readOnly = true)
    public EventResponse getEventResponseByInquiryId(Long inquiryId) {
        return EventResponse.from(getEventByInquiryId(inquiryId));
    }

    /** Returns events visible for the user's role, optionally limited to upcoming work. */
    @Transactional(readOnly = true)
    public List<EventResponse> getEventResponsesForUser(String username, boolean upcomingOnly) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Authenticated user not found"));
        List<Event> events;
        if (user.getRole() == Role.COORDINATOR || user.getRole() == Role.ADMIN) {
            events = upcomingOnly
                    ? eventRepository.findAllActiveEvents(List.of(
                            EventStatus.COMPLETED, EventStatus.CANCELLED, EventStatus.CLOSED))
                    : eventRepository.findAll();
        } else if (user.getRole() == Role.CLIENT) {
            events = eventRepository.findByInquiry_ClientId(user.getId());
        } else if (user.getRole() == Role.VENDOR) {
            Vendor vendor = vendorRepository.findByUserId(user.getId()).orElse(null);
            events = vendor == null ? List.of() : assignmentRepository.findDetailedByVendorId(vendor.getId())
                    .stream()
                    .map(VendorAssignment::getEvent)
                    .distinct()
                    .toList();
        } else {
            events = List.of();
        }

        java.time.LocalDate today = java.time.LocalDate.now();
        return events.stream()
                .filter(event -> !upcomingOnly || (event.getInquiry() != null
                        && event.getInquiry().getEventDate() != null
                        && !event.getInquiry().getEventDate().isBefore(today)
                        && event.getStatus() != EventStatus.COMPLETED
                        && event.getStatus() != EventStatus.CANCELLED
                        && event.getStatus() != EventStatus.CLOSED))
                .map(EventResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<EventResponse> getEventResponsesByStatus(EventStatus status) {
        return eventRepository.findByStatus(status).stream().map(EventResponse::from).toList();
    }

    public List<Event> getAllEvents() {
        log.info("Fetching all events");
        return eventRepository.findAll();
    }

    public List<Event> getEventsByStatus(EventStatus status) {
        log.info("Fetching events with status: {}", status);
        return eventRepository.findByStatus(status);
    }

    public Event getEventByInquiryId(Long inquiryId) {
        log.info("Fetching event for inquiry: {}", inquiryId);
        return eventRepository.findByInquiryId(inquiryId)
                .orElseThrow(() -> new EntityNotFoundException("Event for inquiry", inquiryId));
    }

    /** Updates event details and atomically replaces venue bookings when the venue changes. */
    @Transactional
    public Event updateEvent(Long id, UpdateEventRequest request) {
        log.info("Updating event {}", id);
        Event event = getEventById(id);
        
        Long oldVenueId = event.getVenueId();
        if (request.getName() != null) {
            event.setName(request.getName());
        }
        if (request.getVenue() != null) {
            event.setVenue(request.getVenue());
        }
        if (request.getVenueId() != null) {
            event.setVenueId(request.getVenueId());
        }
        if (request.getVenueDetails() != null) {
            event.setVenueDetails(request.getVenueDetails());
        }
        if (request.getUnfilledCategories() != null) {
            event.setUnfilledCategories(request.getUnfilledCategories());
        }
        
        Event saved = eventRepository.save(event);
        
        // Book or rebook venue if venueId changed.
        // Do NOT swallow BusinessException here: bookVenue joins this transaction,
        // so catching it and returning normally would leave the tx marked
        // rollback-only and surface later as UnexpectedRollbackException.
        // Let it propagate so the update fails cleanly with a 400 (VENUE_CONFLICT).
        if (request.getVenueId() != null && !request.getVenueId().equals(oldVenueId)) {
            Long inquiryId = event.getInquiry() != null ? event.getInquiry().getId() : null;
            if (inquiryId != null) {
                if (oldVenueId != null) {
                    // Keep the old venue from remaining blocked after a successful move.
                    // This update and the new booking share the surrounding transaction,
                    // so a failed booking restores the previous reservation.
                    venueService.cancelVenueBookingsForEvent(saved.getId());
                }
                inquiryRepository.findById(inquiryId)
                    .ifPresent(inquiry -> {
                        venueService.bookVenue(
                            request.getVenueId(),
                            saved.getId(),
                            inquiry.getEventDate(),
                            inquiry.getEndDate()
                        );
                        log.info("Venue {} rebooked for event {} on {}",
                            request.getVenueId(), saved.getId(), inquiry.getEventDate());
                        amendments.recordChange(saved, "VENUE");
                    });
            }
        }
        
        return saved;
    }

    /** Applies a workflow transition and cascades completion or cancellation to reservations. */
    @Transactional
    public Event updateEventStatus(Long id, EventStatus status, Role userRole) {
        log.info("Updating event {} status to {} by {}", id, status, userRole);
        Event event = getEventById(id);

        EventStatus oldStatus = event.getStatus();
        if (oldStatus == status) {
            return event;
        }

        workflowEngine.validateTransition(oldStatus, status, userRole);
        if (status == EventStatus.CONFIRMED) requireVendorCoverage(event);
        if (status == EventStatus.COMPLETED) requireTasksFinished(id);

        workflowEngine.transition(event, status, userRole);
        Event saved = eventRepository.save(event);

        // Cascade assignment status changes when event completes or cancels
        if (status == EventStatus.COMPLETED) {
            vendorService.completeAssignmentsForEvent(id, userRole);
        } else if (status == EventStatus.CANCELLED) {
            vendorService.cancelAssignmentsForEvent(id, userRole);
            venueService.cancelVenueBookingsForEvent(id);
        }

        eventPublisher.publishEvent(new WorkflowTransitionEvent(this, oldStatus, status, "EVENT-" + id, userRole));

        return saved;
    }

    /** A coordinator cannot confirm an event while a required service has no accepted vendor. */
    private void requireVendorCoverage(Event event) {
        List<String> unfilled = vendorService.unfilledCategories(event);
        if (!unfilled.isEmpty()) {
            throw new BusinessException("Vendors have not accepted these services yet: "
                    + String.join(", ", unfilled) + ".", "VENDOR_COVERAGE_INCOMPLETE");
        }
    }

    /** Completion closes the preparation plan, so every remaining task must be finished or removed first. */
    private void requireTasksFinished(Long eventId) {
        List<String> open = openTasks(eventId);
        if (!open.isEmpty()) {
            throw new BusinessException("Finish or remove these tasks before completing the event: "
                    + String.join(", ", open) + ".", "EVENT_TASKS_INCOMPLETE");
        }
    }

    private List<String> openTasks(Long eventId) {
        return checklistService.getPendingChecklist(eventId).stream().map(Checklist::getItemName).sorted().toList();
    }

    /**
     * Keeps an ended event open when tasks are unfinished and tells its coordinator once.
     * Returns false when nothing prevents the scheduled completion.
     */
    @Transactional
    public boolean holdEndedEventWithOpenTasks(Long eventId) {
        List<String> open = openTasks(eventId);
        if (open.isEmpty()) return false;
        Event event = getEventById(eventId);
        User handler = event.getInquiry() == null ? null : event.getInquiry().getCoordinator();
        String title = "Finish the tasks to close this event";
        var destination = com.aicc.eventmanagement.entities.AppNotification.Destination.COORDINATOR_EVENT;
        if (handler != null && !notificationRecords.existsByUserIdAndDestinationAndReferenceIdAndTitle(
                handler.getId(), destination.name(), eventId, title)) {
            notifications.notifyUser(handler.getId(), destination, eventId, title,
                    event.getName() + " has ended but still has unfinished tasks: " + String.join(", ", open)
                            + ". Finish or remove them so the event can be completed.");
        }
        return true;
    }

    @Transactional
    public EventResponse updateEventStatusResponse(Long id, EventStatus status, Role userRole) {
        return EventResponse.from(updateEventStatus(id, status, userRole));
    }

    @Transactional
    public void deleteEvent(Long id) {
        log.info("Deleting event {}", id);
        Event event = getEventById(id);
        eventRepository.delete(event);
    }

    public List<Event> getUpcomingEvents() {
        log.info("Fetching upcoming events");
        return eventRepository.findAllActiveEvents(List.of(EventStatus.COMPLETED, EventStatus.CANCELLED, EventStatus.CLOSED));
    }

    /** Calculates venue, vendor, and checklist contributions to event readiness. */
    @Transactional(readOnly = true)
    public EventReadinessResponse getEventReadiness(Long eventId) {
        Event event = getEventById(eventId);
        boolean venueConfirmed = event.getVenueId() != null && event.getStatus() != EventStatus.CANCELLED;

        List<String> requiredCategories = vendorService.getRequiredCategoriesFor(event);
        List<VendorAssignment> assignments = vendorService.getAssignmentsByEvent(eventId);
        int confirmed = 0;
        int pending = 0;
        for (String category : requiredCategories) {
            Optional<VendorAssignment> latest = assignments.stream()
                    .filter(a -> category.equals(a.getServiceCategory()))
                    .max(Comparator.comparing(VendorAssignment::getId,
                            Comparator.nullsFirst(Comparator.naturalOrder())));
            if (latest.isEmpty()) continue;

            VendorAssignmentStatus status = latest.get().getStatus();
            if (status == VendorAssignmentStatus.ACCEPTED || status == VendorAssignmentStatus.COMPLETED) {
                confirmed++;
            } else if (status == VendorAssignmentStatus.PENDING) {
                pending++;
            }
        }

        List<Checklist> checklist = checklistService.getChecklistByEvent(eventId);
        int totalChecklistItems = checklist.size();
        int completedChecklistItems = (int) checklist.stream().filter(Checklist::isComplete).count();

        int readiness = venueConfirmed ? 30 : 0;
        if (!requiredCategories.isEmpty()) {
            readiness += (int) ((double) confirmed / requiredCategories.size() * 50);
        }
        if (totalChecklistItems > 0) {
            readiness += (int) ((double) completedChecklistItems / totalChecklistItems * 20);
        }

        return EventReadinessResponse.builder()
                .readinessPercentage(readiness)
                .venueConfirmed(venueConfirmed)
                .totalRequiredVendors(requiredCategories.size())
                .confirmedVendors(confirmed)
                .pendingVendors(pending)
                .completedChecklistItems(completedChecklistItems)
                .totalChecklistItems(totalChecklistItems)
                .build();
    }

    /** Previews vendor and venue conflicts before changing an event's dates. */
    @Transactional(readOnly = true)
    public Map<String, Object> analyzeDateChangeImpact(Long eventId, java.time.LocalDate newDate) {
        Event event = getEventById(eventId);
        if (newDate == null) throw new BusinessException("New event date is required", "INVALID_DATE");

        java.time.LocalDate newEndDate = shiftedEndDate(event, newDate);
        List<String> conflicts = new ArrayList<>();
        List<String> reconfirmations = new ArrayList<>();

        for (VendorAssignment assignment : vendorService.getAssignmentsByEvent(eventId)) {
            VendorAssignmentStatus status = assignment.getStatus();
            if (status != VendorAssignmentStatus.ACCEPTED && status != VendorAssignmentStatus.PENDING) continue;
            if (assignment.getVendor() == null) continue;

            boolean available = datesAvailableForVendor(
                    assignment.getVendor().getId(), newDate, newEndDate, eventId);
            String vendorName = assignment.getVendorName() != null
                    ? assignment.getVendorName()
                    : assignment.getVendor().getCompanyName();
            if (!available) {
                conflicts.add(vendorName + " is booked on the new date.");
            } else {
                reconfirmations.add(vendorName + " is available but must reconfirm.");
            }
        }

        boolean venueAvailable = event.getVenueId() == null || venueService.isVenueAvailableForEvent(
                event.getVenueId(), newDate, newEndDate, eventId,
                event.getInquiry() != null ? event.getInquiry().getExpectedAttendees() : null);
        if (!venueAvailable) {
            conflicts.add("The venue is already booked on the new date.");
        }

        Map<String, Object> response = new HashMap<>();
        response.put("newDate", newDate.toString());
        response.put("venueAvailable", venueAvailable);
        response.put("vendorConflicts", conflicts);
        response.put("needsReconfirmation", reconfirmations);
        return response;
    }

    /** Reschedules bookings and generated tasks, then returns affected vendors to confirmation. */
    @Transactional
    public Event changeEventDate(Long eventId, java.time.LocalDate newDate) {
        Event event = getEventById(eventId);
        if (event.getStatus() == EventStatus.CANCELLED || event.getStatus() == EventStatus.COMPLETED
                || event.getStatus() == EventStatus.CLOSED) {
            throw new BusinessException("A completed or cancelled event cannot be rescheduled", "INVALID_STATE");
        }
        if (newDate == null || newDate.isBefore(java.time.LocalDate.now())) {
            throw new BusinessException("New event date must be today or later", "INVALID_DATE");
        }
        Inquiry inquiry = event.getInquiry();
        if (newDate.equals(inquiry.getEventDate())) return event;

        Map<String, Object> impact = analyzeDateChangeImpact(eventId, newDate);
        List<?> vendorConflicts = (List<?>) impact.get("vendorConflicts");
        if (!vendorConflicts.isEmpty() || Boolean.FALSE.equals(impact.get("venueAvailable"))) {
            throw new BusinessException("Resolve date conflicts before changing the event date", "DATE_CONFLICT");
        }

        java.time.LocalDate shiftedEndDate = shiftedEndDate(event, newDate);
        java.time.LocalDate oldDate = inquiry.getEventDate();
        inquiry.setEventDate(newDate);
        if (inquiry.getEndDate() != null) inquiry.setEndDate(shiftedEndDate);
        inquiryRepository.save(inquiry);
        checklistService.rescheduleGeneratedDueDates(eventId, newDate);

        if (event.getVenueId() != null) {
            venueService.rescheduleVenueBookingsForEvent(
                    event.getVenueId(), eventId, newDate, shiftedEndDate);
        }
        int reconfirmations = vendorService.requestVendorReconfirmationForEventDateChange(eventId);
        if (reconfirmations > 0 && event.getStatus() == EventStatus.CONFIRMED) {
            workflowEngine.transition(event, EventStatus.AWAITING_VENDORS, Role.COORDINATOR);
            eventPublisher.publishEvent(new WorkflowTransitionEvent(this, EventStatus.CONFIRMED,
                    EventStatus.AWAITING_VENDORS, "EVENT-" + eventId, Role.COORDINATOR));
        }
        Event saved = eventRepository.save(event);
        amendments.recordChange(saved, "DATE");
        String dateMessage = event.getName() + " moved from " + oldDate + " to " + newDate
                + (shiftedEndDate == null ? "" : " through " + shiftedEndDate)
                + ". Open the event to review its dates and preparation work."
                + (reconfirmations > 0 ? " Affected vendors must accept the new dates." : "");
        notifications.notifyUser(inquiry.getClientId(), com.aicc.eventmanagement.entities.AppNotification.Destination.CLIENT_EVENT,
                eventId, "Your event dates changed", dateMessage);
        if (inquiry.getCoordinator() != null) {
            notifications.notifyUser(inquiry.getCoordinator().getId(),
                    com.aicc.eventmanagement.entities.AppNotification.Destination.COORDINATOR_EVENT,
                    eventId, "Event dates changed", dateMessage);
        }
        return saved;
    }

    @Transactional
    public EventResponse changeEventDateResponse(Long eventId, java.time.LocalDate newDate) {
        return EventResponse.from(changeEventDate(eventId, newDate));
    }

    private java.time.LocalDate shiftedEndDate(Event event, java.time.LocalDate newStartDate) {
        if (event.getInquiry().getEndDate() == null) return null;
        long durationDays = java.time.temporal.ChronoUnit.DAYS.between(
                event.getInquiry().getEventDate(), event.getInquiry().getEndDate());
        return newStartDate.plusDays(Math.max(0, durationDays));
    }

    private boolean datesAvailableForVendor(
            Long vendorId, java.time.LocalDate startDate, java.time.LocalDate endDate, Long eventId) {
        java.time.LocalDate actualEnd = endDate == null ? startDate : endDate;
        java.time.LocalDate date = startDate;
        while (!date.isAfter(actualEnd)) {
            if (!vendorService.isVendorAvailableForEvent(vendorId, date, eventId)) return false;
            date = date.plusDays(1);
        }
        return true;
    }
}
