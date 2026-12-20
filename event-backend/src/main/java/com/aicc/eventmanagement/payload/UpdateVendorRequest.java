package com.aicc.eventmanagement.payload;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.time.LocalDate;

/**
 * Partial vendor profile update; setter-tracked fields distinguish omitted values from explicit clearing.
 */
@Getter
@Setter
public class UpdateVendorRequest {

    @Size(max = 255)
    private String companyName;

    @Size(max = 100)
    private String serviceCategory;

    private String description;

    @Size(max = 64)
    private String tin;

    @JsonIgnore
    private boolean tinProvided;

    public void setTin(String value) {
        tin = value;
        tinProvided = true;
    }

    @Size(max = 20)
    private String phone;

    @Email
    @Size(max = 100)
    private String email;

    private Boolean active;

    private LocalDate insuranceExpiryDate;

    @JsonIgnore
    private boolean insuranceExpiryDateProvided;

    public void setInsuranceExpiryDate(LocalDate value) {
        insuranceExpiryDate = value;
        insuranceExpiryDateProvided = true;
    }
}
