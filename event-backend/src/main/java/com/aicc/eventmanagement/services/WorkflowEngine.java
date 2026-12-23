package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.enums.EventStatus;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.enums.VendorAssignmentStatus;
import com.aicc.eventmanagement.entities.Event;
import com.aicc.eventmanagement.entities.Inquiry;
import com.aicc.eventmanagement.entities.VendorAssignment;
import com.aicc.eventmanagement.repositories.VendorAssignmentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.PostConstruct;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Checks which status changes are allowed for inquiries, events, and vendor assignments. */
@Service
public class WorkflowEngine {

    private final Map<EventStatus, Set<EventStatus>> transitionTable = new HashMap<>();
    private final Map<String, Set<Role>> transitionRoleMap = new HashMap<>();

    // Assignment status transitions (not event status)
    private final Map<VendorAssignmentStatus, Set<VendorAssignmentStatus>> assignmentTransitionTable = new HashMap<>();
    private final Map<String, Set<Role>> assignmentTransitionRoleMap = new HashMap<>();

    /** Lists allowed status changes and checks that every change has an authorized role. */
    @PostConstruct
    public void init() {

        // 1. EVENT TRANSITION TABLE
        transitionTable.put(EventStatus.INQUIRY_SUBMITTED,
                Set.of(EventStatus.PROPOSAL_SENT, EventStatus.CLOSED));
        transitionTable.put(EventStatus.PROPOSAL_SENT,
                Set.of(EventStatus.PROPOSAL_ACCEPTED, EventStatus.PROPOSAL_REJECTED));
        transitionTable.put(EventStatus.PROPOSAL_ACCEPTED,
                Set.of(EventStatus.EVENT_CREATED, EventStatus.PROPOSAL_SENT));
        transitionTable.put(EventStatus.PROPOSAL_REJECTED, Set.of());
        transitionTable.put(EventStatus.EVENT_CREATED,
                Set.of(EventStatus.AWAITING_VENDORS, EventStatus.NEEDS_COORDINATOR, EventStatus.CONFIRMED,
                        EventStatus.CLOSED));
        transitionTable.put(EventStatus.CLOSED, Set.of());

        transitionTable.put(EventStatus.AWAITING_VENDORS,
                Set.of(EventStatus.CONFIRMED, EventStatus.NEEDS_COORDINATOR, EventStatus.CANCELLED));
        transitionTable.put(EventStatus.CONFIRMED,
                Set.of(EventStatus.COMPLETED, EventStatus.CANCELLED, EventStatus.AWAITING_VENDORS));
        transitionTable.put(EventStatus.NEEDS_COORDINATOR,
                Set.of(EventStatus.AWAITING_VENDORS, EventStatus.CONFIRMED, EventStatus.CANCELLED));
        transitionTable.put(EventStatus.COMPLETED, Set.of());
        transitionTable.put(EventStatus.CANCELLED, Set.of());

        // 2. ROLE MAP
        transitionRoleMap.put("INQUIRY_SUBMITTED_PROPOSAL_SENT", Set.of(Role.COORDINATOR));
        transitionRoleMap.put("INQUIRY_SUBMITTED_CLOSED", Set.of(Role.CLIENT, Role.COORDINATOR));

        transitionRoleMap.put("PROPOSAL_SENT_PROPOSAL_ACCEPTED", Set.of(Role.CLIENT));
        transitionRoleMap.put("PROPOSAL_SENT_PROPOSAL_REJECTED", Set.of(Role.CLIENT));

        transitionRoleMap.put("PROPOSAL_ACCEPTED_EVENT_CREATED", Set.of(Role.COORDINATOR));
        transitionRoleMap.put("PROPOSAL_ACCEPTED_PROPOSAL_SENT", Set.of(Role.COORDINATOR));

        transitionRoleMap.put("EVENT_CREATED_AWAITING_VENDORS", Set.of(Role.COORDINATOR));
        transitionRoleMap.put("EVENT_CREATED_NEEDS_COORDINATOR", Set.of(Role.COORDINATOR));
        // A booking with no external services has nothing left to wait for once the venue is reserved.
        transitionRoleMap.put("EVENT_CREATED_CONFIRMED", Set.of(Role.COORDINATOR));
        transitionRoleMap.put("EVENT_CREATED_CLOSED", Set.of(Role.ADMIN));

        transitionRoleMap.put("AWAITING_VENDORS_CONFIRMED", Set.of(Role.VENDOR));
        transitionRoleMap.put("AWAITING_VENDORS_NEEDS_COORDINATOR", Set.of(Role.VENDOR, Role.COORDINATOR));
        transitionRoleMap.put("AWAITING_VENDORS_CANCELLED", Set.of(Role.CLIENT, Role.COORDINATOR));

        transitionRoleMap.put("CONFIRMED_COMPLETED", Set.of(Role.ADMIN, Role.COORDINATOR));
        transitionRoleMap.put("CONFIRMED_CANCELLED", Set.of(Role.CLIENT, Role.COORDINATOR));
        transitionRoleMap.put("CONFIRMED_AWAITING_VENDORS", Set.of(Role.COORDINATOR));

        // NEEDS_COORDINATOR → AWAITING_VENDORS is produced by the event rollup.
        // COORDINATOR triggers it via manualAssign/autoAssign; VENDOR triggers it
        // by claiming an OPEN assignment (claimOpenAssignment), which resolves the
        // stuck category and un-sticks the event.
        transitionRoleMap.put("NEEDS_COORDINATOR_AWAITING_VENDORS", Set.of(Role.COORDINATOR, Role.VENDOR));
        transitionRoleMap.put("NEEDS_COORDINATOR_CONFIRMED", Set.of(Role.VENDOR, Role.COORDINATOR));
        transitionRoleMap.put("NEEDS_COORDINATOR_CANCELLED", Set.of(Role.CLIENT, Role.COORDINATOR));

        // 3. ASSIGNMENT STATUS TRANSITIONS
        //
        // DECLINED and EXPIRED are now terminal. A failed attempt is a permanent
        // historical fact, so the system reacts to one by INSERTING a new row (the
        // next ranked offer, or an unclaimed OPEN pool row) rather than rewriting
        // the failed one. The old DECLINED -> OPEN edge recycled the declining
        // vendor's row into the pool, and the subsequent claim overwrote vendor_id,
        // erasing that vendor from the history and from findTriedVendorIds, which
        // let the ranker re-offer the same event to a vendor who had already said no.
        //
        // PENDING -> OPEN remains deliberately absent: nothing produces it.
        assignmentTransitionTable.put(VendorAssignmentStatus.PENDING,
                Set.of(VendorAssignmentStatus.ACCEPTED,
                        VendorAssignmentStatus.DECLINED,
                        VendorAssignmentStatus.EXPIRED,
                        VendorAssignmentStatus.CANCELLED));
        assignmentTransitionTable.put(VendorAssignmentStatus.OPEN,
                Set.of(VendorAssignmentStatus.PENDING, VendorAssignmentStatus.CANCELLED));
        assignmentTransitionTable.put(VendorAssignmentStatus.DECLINED, Set.of());
        assignmentTransitionTable.put(VendorAssignmentStatus.EXPIRED, Set.of());
        // ACCEPTED is NOT terminal: when its event completes, it transitions to COMPLETED.
        // The cascade (EventService.updateEventStatus) drives this transition when the event
        // status changes to COMPLETED or CANCELLED.
        assignmentTransitionTable.put(VendorAssignmentStatus.ACCEPTED,
                Set.of(VendorAssignmentStatus.COMPLETED,
                        VendorAssignmentStatus.CANCELLED,
                        VendorAssignmentStatus.PENDING));
        assignmentTransitionTable.put(VendorAssignmentStatus.COMPLETED, Set.of());
        assignmentTransitionTable.put(VendorAssignmentStatus.CANCELLED, Set.of());

        // 4. ASSIGNMENT ROLE MAP
        assignmentTransitionRoleMap.put("PENDING_ACCEPTED", Set.of(Role.VENDOR));
        assignmentTransitionRoleMap.put("PENDING_DECLINED", Set.of(Role.VENDOR));

        // PENDING -> EXPIRED is produced by the scheduler when an offer passes its
        // expires_at without an answer. It is attributed to VENDOR because the cause
        // is the vendor failing to act, exactly as with a decline. That attribution
        // also keeps the resulting event rollup inside the roles already permitted
        // for AWAITING_VENDORS -> NEEDS_COORDINATOR. ADMIN is allowed so the same
        // transition can be driven manually.
        assignmentTransitionRoleMap.put("PENDING_EXPIRED", Set.of(Role.VENDOR, Role.ADMIN));

        // OPEN -> PENDING is produced by a vendor claiming the pool (claimOpenAssignment,
        // Role.VENDOR) or a coordinator forcing a vendor onto it
        // (forceAssignToOpenAssignment, Role.COORDINATOR).
        assignmentTransitionRoleMap.put("OPEN_PENDING", Set.of(Role.VENDOR, Role.COORDINATOR));
        assignmentTransitionRoleMap.put("ACCEPTED_PENDING", Set.of(Role.COORDINATOR, Role.ADMIN));
        assignmentTransitionRoleMap.put("OPEN_CANCELLED", Set.of(Role.ADMIN, Role.COORDINATOR, Role.CLIENT));

        // CANCELLED from PENDING: admin/coordinator/client can cancel a pending assignment
        assignmentTransitionRoleMap.put("PENDING_CANCELLED", Set.of(Role.ADMIN, Role.COORDINATOR, Role.CLIENT));

        // ACCEPTED -> COMPLETED: event completion cascade (coordinator/admin)
        assignmentTransitionRoleMap.put("ACCEPTED_COMPLETED", Set.of(Role.ADMIN, Role.COORDINATOR));
        // ACCEPTED -> CANCELLED: event cancellation cascade (coordinator/admin/client)
        assignmentTransitionRoleMap.put("ACCEPTED_CANCELLED", Set.of(Role.ADMIN, Role.COORDINATOR, Role.CLIENT));

        // COMPLETED, CANCELLED, DECLINED and EXPIRED are terminal: they have no
        // outgoing transitions, so no role map entries exist for transitions out of them.

        // 5. INVARIANT CHECKS
        // Terminal states must not have outgoing transitions.
        for (EventStatus status : EventStatus.values()) {
            Set<EventStatus> outgoing = transitionTable.getOrDefault(status, Set.of());
            if (status.isTerminal() && !outgoing.isEmpty()) {
                throw new IllegalStateException(
                        "Terminal state " + status + " has outgoing transitions: " + outgoing
                );
            }
        }

        // Every non-terminal state must declare at least one outgoing transition.
        for (EventStatus status : EventStatus.values()) {
            Set<EventStatus> outgoing = transitionTable.getOrDefault(status, Set.of());
            if (!status.isTerminal() && outgoing.isEmpty()) {
                throw new IllegalStateException(
                        "Non-terminal state " + status + " has no outgoing transitions"
                );
            }
        }

        // Every transition listed must have a role map entry.
        for (Map.Entry<EventStatus, Set<EventStatus>> entry : transitionTable.entrySet()) {
            for (EventStatus to : entry.getValue()) {
                String key = entry.getKey().name() + "_" + to.name();
                if (!transitionRoleMap.containsKey(key)) {
                    throw new IllegalStateException(
                            "Missing role map entry for transition: " + key
                    );
                }
            }
        }

        // The same three invariants apply to the assignment table, so the two tables
        // cannot drift apart either. Non-terminal assignment states are PENDING,
        // ACCEPTED and OPEN; everything else is terminal.
        for (VendorAssignmentStatus status : VendorAssignmentStatus.values()) {
            Set<VendorAssignmentStatus> outgoing =
                    assignmentTransitionTable.getOrDefault(status, Set.of());

            if (status.isTerminal() && !outgoing.isEmpty()) {
                throw new IllegalStateException(
                        "Terminal assignment state " + status + " has outgoing transitions: " + outgoing
                );
            }
            if (!status.isTerminal() && outgoing.isEmpty()) {
                throw new IllegalStateException(
                        "Non-terminal assignment state " + status + " has no outgoing transitions"
                );
            }
        }

        for (Map.Entry<VendorAssignmentStatus, Set<VendorAssignmentStatus>> entry
                : assignmentTransitionTable.entrySet()) {
            for (VendorAssignmentStatus to : entry.getValue()) {
                String key = entry.getKey().name() + "_" + to.name();
                if (!assignmentTransitionRoleMap.containsKey(key)) {
                    throw new IllegalStateException(
                            "Missing assignment role map entry for transition: " + key
                    );
                }
            }
        }
    }

    // ===== EVENT METHODS =====

    /** Services keep transaction boundaries and side effects; the engine owns lifecycle state writes. */
    /** Validates and applies an inquiry state change. */
    public void transition(Inquiry inquiry, EventStatus to, Role role) {
        validateTransition(inquiry.getStatus(), to, role);
        inquiry.setStatus(to);
    }

    /** Validates and applies an event state change. */
    public void transition(Event event, EventStatus to, Role role) {
        validateTransition(event.getStatus(), to, role);
        event.setStatus(to);
    }

    /** Validates and applies an assignment state change. */
    public void transition(VendorAssignment assignment, VendorAssignmentStatus to, Role role) {
        validateAssignmentTransition(assignment.getStatus(), to, role);
        assignment.setStatus(to);
    }

    /** Initializes a new inquiry at the first state in its lifecycle. */
    public Inquiry startInquiry(Inquiry inquiry) {
        requireNew(inquiry.getId(), inquiry.getStatus());
        inquiry.setStatus(EventStatus.INQUIRY_SUBMITTED);
        return inquiry;
    }

    /** Initializes a direct event only when it has no ID or conflicting state. */
    public Event startEvent(Event event) {
        if (event.getId() != null || (event.getStatus() != null && event.getStatus() != EventStatus.EVENT_CREATED)) {
            throw new IllegalStateException("A new event must start at EVENT_CREATED without an ID.");
        }
        event.setStatus(EventStatus.EVENT_CREATED);
        return event;
    }

    /** Initializes a new vendor offer at PENDING. */
    public VendorAssignment startAssignment(VendorAssignment assignment) {
        requireNew(assignment.getId(), assignment.getStatus());
        assignment.setStatus(VendorAssignmentStatus.PENDING);
        return assignment;
    }

    private void requireNew(Long id, Object status) {
        if (id != null || status != null) {
            throw new IllegalStateException("New workflow records must start without an ID or status.");
        }
    }

    /** The conditional database write preserves one winner when two vendors claim together. */
    public int claimOpenAssignment(VendorAssignmentRepository repository, Long id, Long vendorId,
                                   java.time.LocalDateTime deadline, Role role) {
        validateAssignmentTransition(VendorAssignmentStatus.OPEN, VendorAssignmentStatus.PENDING, role);
        return repository.claimOpenAssignment(id, vendorId, deadline);
    }

    public boolean isValidTransition(EventStatus from, EventStatus to) {
        return transitionTable.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * Returns whether the given state can transition to CANCELLED.
     * Terminal states cannot — they have no outgoing transitions at all.
     */
    public boolean canBeCancelled(EventStatus state) {
        return transitionTable.getOrDefault(state, Set.of()).contains(EventStatus.CANCELLED);
    }

    /** Rejects event lifecycle edges that are invalid or unauthorized for the acting role. */
    public void validateTransition(EventStatus from, EventStatus to, Role userRole) {
        if (!isValidTransition(from, to)) {
            throw new IllegalStateException(
                    String.format("Invalid transition: %s -> %s is not allowed.", from, to)
            );
        }

        String key = from.name() + "_" + to.name();
        Set<Role> allowedRoles = transitionRoleMap.get(key);

        if (allowedRoles == null || !allowedRoles.contains(userRole)) {
            throw new SecurityException(
                    String.format("Role %s is not authorized for transition %s -> %s. Allowed: %s",
                            userRole, from, to, allowedRoles)
            );
        }
    }

    // ===== ASSIGNMENT METHODS =====

    public boolean isValidAssignmentTransition(VendorAssignmentStatus from, VendorAssignmentStatus to) {
        return assignmentTransitionTable.getOrDefault(from, Set.of()).contains(to);
    }

    /** Rejects assignment lifecycle edges that are invalid or unauthorized for the acting role. */
    public void validateAssignmentTransition(VendorAssignmentStatus from, VendorAssignmentStatus to, Role userRole) {
        if (!isValidAssignmentTransition(from, to)) {
            throw new IllegalStateException(
                    String.format("Invalid assignment transition: %s -> %s is not allowed.", from, to)
            );
        }

        String key = from.name() + "_" + to.name();
        Set<Role> allowedRoles = assignmentTransitionRoleMap.get(key);

        if (allowedRoles == null || !allowedRoles.contains(userRole)) {
            throw new SecurityException(
                    String.format("Role %s is not authorized for assignment transition %s -> %s. Allowed: %s",
                            userRole, from, to, allowedRoles)
            );
        }
    }

}
