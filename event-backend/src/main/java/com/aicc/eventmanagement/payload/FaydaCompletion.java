package com.aicc.eventmanagement.payload;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record FaydaCompletion(
        @NotBlank @Size(max = 4096) String code,
        @NotBlank @Size(max = 256) String state,
        @NotBlank @Size(max = 4096) String ticket) {
}
