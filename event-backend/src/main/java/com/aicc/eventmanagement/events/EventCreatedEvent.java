package com.aicc.eventmanagement.events;

import com.aicc.eventmanagement.entities.Event;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/** Lets other parts of the application react when an event is created. */
@Getter
public class EventCreatedEvent extends ApplicationEvent {
    private final Event event;

    public EventCreatedEvent(Object source, Event event) {
        super(source);
        this.event = event;
    }
}