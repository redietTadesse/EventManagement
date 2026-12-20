package com.aicc.eventmanagement.payload;

/**
 * Acknowledgement returned after a vendor application is submitted.
 */
public record VendorApplyResponse(String message, String companyName, String username) {}
