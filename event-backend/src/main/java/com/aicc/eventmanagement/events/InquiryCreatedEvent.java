package com.aicc.eventmanagement.events;

import com.aicc.eventmanagement.entities.Inquiry;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/** Lets other parts of the application react when a client submits an inquiry. */
@Getter
public class InquiryCreatedEvent extends ApplicationEvent {
    private final Inquiry inquiry;

    public InquiryCreatedEvent(Object source, Inquiry inquiry) {
        super(source);
        this.inquiry = inquiry;
    }
}