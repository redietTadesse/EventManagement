package com.aicc.eventmanagement.entities;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.LocalDateTime;

/**
 * A user-facing notification with a destination and optional reference used to build its in-app link.
 */
@Entity
@Table(name = "notifications")
@Getter
@Setter
public class AppNotification {
    public enum Destination {
        CLIENT_INQUIRY("/client/inquiries/"), COORDINATOR_INQUIRY("/coordinator/inquiries/"),
        VENDOR_ASSIGNMENT("/vendor/assignments/"), CLIENT_EVENT("/client/events/"),
        COORDINATOR_EVENT("/coordinator/events/"), ADMIN_OVERVIEW("/admin/dashboard"),
        ADMIN_VENDOR_APPLICATIONS("/admin/vendor-applications");

        private final String prefix;

        Destination(String prefix) { this.prefix = prefix; }

        public String path(Long id) {
            return this == ADMIN_OVERVIEW || this == ADMIN_VENDOR_APPLICATIONS ? prefix : prefix + id;
        }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String message;

    @Column(name = "is_read")
    private boolean read;

    @Column(name = "type", nullable = false, length = 50)
    private String destination;

    @Column(name = "reference_id")
    private Long referenceId;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
