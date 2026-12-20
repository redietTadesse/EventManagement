package com.aicc.eventmanagement.payload;

import java.util.Map;

/**
 * Aggregate counts and event totals grouped by status for the dashboard.
 */
public record DashboardStatsResponse(
        long totalUsers,
        long activeUsers,
        long activeVendors,
        long totalEvents,
        Map<String, Long> eventsByStatus
) {
}