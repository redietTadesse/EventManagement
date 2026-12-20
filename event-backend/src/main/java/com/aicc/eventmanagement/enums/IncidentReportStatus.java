package com.aicc.eventmanagement.enums;

/** Tracks coordinator review of an incident report; only confirmed reports count as strikes. */
public enum IncidentReportStatus {
    PENDING,    // filed by client, awaiting coordinator review
    CONFIRMED,  // coordinator verified -> counts as strike
    REJECTED    // coordinator dismissed -> no strike
}