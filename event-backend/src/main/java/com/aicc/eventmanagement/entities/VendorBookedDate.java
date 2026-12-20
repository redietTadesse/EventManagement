package com.aicc.eventmanagement.entities;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;

/**
 * A date when a vendor is already booked and cannot take another assignment.
 */
@Entity
@Table(name = "vendor_booked_dates")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class VendorBookedDate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "vendor_id", nullable = false)
    private Vendor vendor;

    @Column(name = "booked_date", nullable = false)
    private LocalDate bookedDate;
}