
package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.AppNotification;
import com.aicc.eventmanagement.entities.AppNotification.Destination;
import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.exceptions.EntityNotFoundException;
import com.aicc.eventmanagement.payload.NotificationResponse;
import com.aicc.eventmanagement.repositories.AppNotificationRepository;
import com.aicc.eventmanagement.repositories.UserRepository;

import java.time.LocalDateTime;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Persists in-app notifications and publishes email requests for active users. */
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final AppNotificationRepository appNotificationRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher events;

    public record EmailRequested(
            String recipient,
            String title,
            String message,
            String path,
            boolean accountSecurity
    ) {
        public EmailRequested(String recipient, String title, String message, String path) {
            this(recipient, title, message, path, false);
        }
    }

    /** Lists a recipient's notifications newest first. */
    @Transactional(readOnly = true)
    public Page<NotificationResponse> list(Long recipientId, Pageable pageable) {
        return appNotificationRepository.findByUserIdOrderByCreatedAtDescIdDesc(recipientId, pageable)
                .map(NotificationResponse::from);
    }

    /** Counts unread notifications for one recipient. */
    @Transactional(readOnly = true)
    public long unreadCount(Long recipientId) {
        return appNotificationRepository.countByUserIdAndReadFalse(recipientId);
    }

    /** Marks a notification read only when it belongs to the requested recipient. */
    @Transactional
    public void markRead(Long id, Long recipientId) {
        AppNotification notification = appNotificationRepository.findByIdAndUserId(id, recipientId)
                .orElseThrow(() -> new EntityNotFoundException("Notification", id));
        notification.setRead(true);
    }

    /** Marks all notifications belonging to the recipient as read. */
    @Transactional
    public void markAllRead(Long recipientId) {
        appNotificationRepository.markAllRead(recipientId);
    }

    /** Creates the in-app item and, unless the person turned emails off, queues the matching email. */
    @Transactional
    public void notifyUser(
            Long userId,
            Destination destination,
            Long referenceId,
            String title,
            String message) {

        if (userId == null) {
            return;
        }

        User user = userRepository.findById(userId).orElse(null);

        if (user == null || !user.isActive()) {
            return;
        }

        AppNotification item = new AppNotification();
        item.setUserId(userId);
        item.setDestination(destination.name());
        item.setReferenceId(referenceId);
        item.setTitle(title);
        item.setMessage(message);
        item.setCreatedAt(LocalDateTime.now());

        appNotificationRepository.save(item);

        if (user.isEmailNotifications()) {
            requestEmail(user.getEmail(), title, message, destination.path(referenceId));
        }
    }

    /** Publishes an email request only when a non-blank recipient address is available. */
    @Transactional
    public void requestEmail(String email, String title, String message, String path) {
        if (email != null && !email.isBlank()) {
            events.publishEvent(new EmailRequested(email.strip(), title, message, path));
        }
    }
}
