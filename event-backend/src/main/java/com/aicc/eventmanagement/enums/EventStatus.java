package com.aicc.eventmanagement.enums;

/**
 * Statuses used as inquiries progress and become events.
 *
 * <p>The helper methods keep decisions about finished states, client edits, and coordinator work
 * consistent across the workflow.
 */
public enum EventStatus {
    INQUIRY_SUBMITTED,
    PROPOSAL_SENT,
    PROPOSAL_ACCEPTED,
    PROPOSAL_REJECTED,
    CLOSED,
    EVENT_CREATED,
    AWAITING_VENDORS,
    NEEDS_COORDINATOR,
    CONFIRMED,
    COMPLETED,
    CANCELLED;

    public boolean isTerminal() {
        return this == PROPOSAL_REJECTED || this == CLOSED || this == COMPLETED || this == CANCELLED;
    }

    public boolean isEditableByClient() {
        return this == INQUIRY_SUBMITTED || this == PROPOSAL_SENT || this == PROPOSAL_ACCEPTED;
    }

    public boolean requiresCoordinatorAction() {
        return this == NEEDS_COORDINATOR || this == PROPOSAL_SENT;
    }
}
