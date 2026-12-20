package com.aicc.eventmanagement.payload;

import java.util.List;

/**
 * A page of notifications, page details, and the number the user has not read.
 */
public record NotificationPage(
        List<NotificationResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext,
        long unreadCount) {
}