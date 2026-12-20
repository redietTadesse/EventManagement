package com.aicc.eventmanagement.payload;

import lombok.Data;

import java.util.List;

/**
 * Categories a client confirms from a proposal, with its version so stale confirmations can be rejected.
 */
@Data
public class ConfirmCategoriesRequest {
    private List<String> categories;
    private Integer proposalVersion;
}
