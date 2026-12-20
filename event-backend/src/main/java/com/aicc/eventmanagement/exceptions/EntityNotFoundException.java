package com.aicc.eventmanagement.exceptions;

/** Reports a missing record; the type and ID are optional when the caller has no details. */
public class EntityNotFoundException extends RuntimeException {
    private final String entityType;
    private final Long entityId;

    public EntityNotFoundException(String message) {
        super(message);
        this.entityType = null;
        this.entityId = null;
    }

    public EntityNotFoundException(String entityType, Long entityId) {
        super(String.format("%s not found with id: %d", entityType, entityId));
        this.entityType = entityType;
        this.entityId = entityId;
    }

    public String getEntityType() {
        return entityType;
    }

    public Long getEntityId() {
        return entityId;
    }
}