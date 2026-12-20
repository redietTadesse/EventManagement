package com.aicc.eventmanagement.payload;

import com.aicc.eventmanagement.enums.EventStatus;
import lombok.Data;

/**
 * Compact event identity and status embedded in an inquiry response.
 */
@Data
public class EventSummary {
    private Long id;
    private String name;
    private EventStatus status;
}