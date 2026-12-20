package com.aicc.eventmanagement.events;

import lombok.Getter;
import com.aicc.eventmanagement.entities.VendorAssignment;
import org.springframework.context.ApplicationEvent;

/**
 * Lets notification handlers respond when a vendor offer or assignment changes.
 *
 * <p>The response time helps distinguish a new offer from the vendor's reply to it.
 */
@Getter
public class VendorAssignmentEvent extends ApplicationEvent {
    private final VendorAssignment assignment;

    public VendorAssignmentEvent(Object source, VendorAssignment assignment) {
        super(source);
        this.assignment = assignment;
    }
}
