package com.aicc.eventmanagement.payload;

import java.time.Instant;

/** Registration details are visible only to administrators. */
public record VendorRegistrationResponse(String tin, Instant faydaSandboxVerifiedAt) {}
