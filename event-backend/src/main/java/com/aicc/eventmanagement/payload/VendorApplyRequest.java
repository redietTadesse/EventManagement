package com.aicc.eventmanagement.payload;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * Vendor onboarding details submitted for administrator review.
 */
@Getter
@Setter
public class VendorApplyRequest {

    public static final String PASSWORD_PATTERN = "[ -~]{8,72}";
    public static final String PASSWORD_MESSAGE = "Use a password of 8 to 72 characters (letters, numbers, spaces or symbols).";

    @NotBlank
    @Size(max = 255)
    private String companyName;

    @NotBlank
    @Size(max = 100)
    private String contactPerson;

    @NotBlank
    @Email
    @Size(max = 100)
    private String email;

    @NotBlank
    @Size(max = 20)
    private String phone;

    @NotBlank
    @Size(max = 100)
    private String serviceCategory;

    @Pattern(regexp = PASSWORD_PATTERN, message = PASSWORD_MESSAGE)
    private String password;

    @NotBlank
    @Size(max = 4000)
    private String description;

    @Size(max = 255)
    private String website;

    private Integer establishedYear;

    @Valid
    private FaydaCompletion fayda;
}
