package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.*;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.lang.Nullable;
import org.springframework.mail.MailException;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Sends workflow email notifications and maintains the development email log. */
@Service
@Slf4j
public class EmailService {
    private static final String WORKFLOW_HTML = workflowTemplate("html");
    private static final String WORKFLOW_TEXT = workflowTemplate("txt");


    private final JavaMailSender mailSender;
    private final RestClient emailApi = createEmailApi();

    public EmailService(@Nullable JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    @Value("${app.email.from:noreply@aicc.et}")
    private String fromEmail;

    @Value("${app.email.resend-api-key:}")
    private String resendApiKey;

    @Value("${app.email.smtp-only:true}")
    private boolean smtpOnly;

    @Value("${app.email.enabled:true}")
    private boolean emailEnabled;

    /**
     * NOTE: this default only applies when app.base-url is ABSENT from the
     * properties. A present-but-empty "app.base-url=" resolves to "" and every
     * link below renders without a host.
     */
    @Value("${app.base-url:http://localhost:8080}")
    private String baseUrl;

    @Value("${app.email.recipient-override:}")
    private String recipientOverride;

    @Value("${app.frontend-url:http://localhost:5173}")
    private String frontendUrl;

    private static RestClient createEmailApi() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(5000);
        return RestClient.builder().requestFactory(factory).build();
    }

    /** Sends an email request published by NotificationService. */
    public void sendWorkflowNotification(NotificationService.EmailRequested notice) {
        String url = notice.path() == null ? "" : frontendUrl.replaceAll("/+$", "") + notice.path();
        String action = "Open in AICC";
        if (!url.isEmpty() && notice.path().startsWith("/vendor-application/verify-email")) {
            action = "Verify email and set password";
        } else if (!url.isEmpty() && notice.path().startsWith("/reset-password")) {
            action = "Choose your password";
        } else if ("/login/vendor".equals(notice.path())) {
            action = "Sign in to the vendor portal";
        }
        String textLink = url.isEmpty() ? "" : "\n\n" + action + ": " + url;
        String htmlLink = url.isEmpty() ? "" : """
                <table role="presentation" cellspacing="0" cellpadding="0" style="margin-top:22px">
                  <tr><td bgcolor="#65427a" style="border-radius:8px;mso-padding-alt:12px 18px">
                    <a href="%s" style="display:inline-block;padding:12px 18px;color:#ffffff;font-size:15px;line-height:1.3;font-weight:bold;text-decoration:none">%s</a>
                  </td></tr>
                </table>
                """.formatted(HtmlUtils.htmlEscape(url), HtmlUtils.htmlEscape(action));
        sendEmail(notice.recipient(), notice.title() + " – AICC",
                WORKFLOW_TEXT.formatted(notice.title(), notice.message(), textLink),
                WORKFLOW_HTML.formatted(HtmlUtils.htmlEscape(notice.title()), HtmlUtils.htmlEscape(notice.message()), htmlLink),
                !notice.accountSecurity());
    }

    public void sendTestEmail(String recipient) {
        sendEmail(recipient, "AICC email delivery test",
                "This is a test email requested from the AICC Event Portal.", null, false);
    }

    private static String workflowTemplate(String extension) {
        try (var stream = new ClassPathResource("email/workflow." + extension).getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Could not load the AICC workflow email template", e);
        }
    }

    private boolean sendThroughEmailApi(String to, String subject, String textBody, String htmlBody) {
        if (smtpOnly || resendApiKey == null || resendApiKey.isBlank()) return false;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", fromEmail);
        payload.put("to", List.of(to));
        payload.put("subject", subject);
        if (textBody != null) payload.put("text", textBody);
        if (htmlBody != null) payload.put("html", htmlBody);
        for (int attempt = 1; ; attempt++) {
            try {
                emailApi.post().uri("https://api.resend.com/emails")
                        .headers(headers -> headers.setBearerAuth(resendApiKey.strip()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve().toBodilessEntity();
                recordDelivery("ACCEPTED_BY_MAIL_SERVER", to, subject);
                return true;
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                if (status == 429 && pauseBeforeRetry(attempt)) continue;
                recordDelivery(status == 401 || status == 403 ? "FAILED_AUTHENTICATION" : "FAILED_DELIVERY", to, subject);
                log.error("Resend rejected '{}' with HTTP {}{}", subject, status,
                        (status == 401 || status == 403) ? " (check RESEND_API_KEY and APP_EMAIL_FROM domain)" : "");
                return true;
            } catch (RestClientException e) {
                recordDelivery("FAILED_DELIVERY", to, subject);
                log.error("Resend request failed for '{}': {}", subject, e.getClass().getSimpleName());
                return true;
            }
        }
    }

    private boolean pauseBeforeRetry(int attempt) {
        if (attempt >= 3) return false;
        try {
            Thread.sleep(1000L * attempt);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Store of sent emails for testing/demo purposes.
     * In production, this would not exist — emails would be sent directly.
     */
    private final List<String> emailLog = Collections.synchronizedList(new ArrayList<>());

    // ============ NOTIFICATION TEMPLATES ============

    /**
     * 1. New Inquiry → Coordinator gets notified
     */
    /** Notifies coordinators that a client submitted an inquiry. */
    public void sendNewInquiryNotification(Inquiry inquiry, String coordinatorEmail) {
        String subject = "📋 New Event Inquiry: " + (inquiry.getEventName() != null ? inquiry.getEventName() : inquiry.getEventType());

        String body = String.format("""
                Hello Coordinator,

                A new event inquiry has been submitted.

                ─────────────────────────────────────
                Event Type: %s
                Client: %s
                Date: %s
                Expected Attendees: %d
                Requirements: %s
                ─────────────────────────────────────

                View inquiry: %s/coordinator/inquiries/%d

                AICC Event Management System
                """,
                (inquiry.getEventName() != null ? inquiry.getEventName() : inquiry.getEventType()),
                inquiry.getClientName(),
                inquiry.getEventDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                inquiry.getExpectedAttendees(),
                inquiry.getRequirements() != null ? inquiry.getRequirements() : "None specified",
                baseUrl,
                inquiry.getId()
        );

        sendEmail(coordinatorEmail, subject, body);
    }

    /**
     * 2. Proposal Sent → Client gets notified (HTML with direct action links)
     */
    /** Sends the proposal decision link to the client. */
    public void sendProposalNotification(Inquiry inquiry, String clientEmail) {
        String subject = "📝 Your Event Proposal is Ready – AICC";

        // Parse proposal details from JSON
        String venue = "TBD";
        Integer price = 0;
        String terms = "";
        try {
            if (inquiry.getProposal() != null) {
                com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                java.util.Map<String, Object> proposalMap = mapper.readValue(inquiry.getProposal(),
                        new com.fasterxml.jackson.core.type.TypeReference<>() {});
                venue = (String) proposalMap.getOrDefault("venue", "TBD");
                price = proposalMap.get("price") != null ? ((Number) proposalMap.get("price")).intValue() : 0;
                terms = (String) proposalMap.getOrDefault("terms", "");
            }
        } catch (Exception e) {
            log.warn("Could not parse proposal JSON for email", e);
        }

        String htmlBody = String.format("""
                <!DOCTYPE html>
                <html>
                <body style="font-family: Arial, sans-serif; max-width: 600px; margin: 0 auto; padding: 20px;">
                    <div style="background: #4f46e5; color: white; padding: 20px; border-radius: 10px 10px 0 0; text-align: center;">
                        <h1 style="margin: 0;">AICC Event Management</h1>
                    </div>
                    
                    <div style="background: #f9fafb; padding: 30px; border: 1px solid #e5e7eb;">
                        <h2 style="color: #1f2937; margin-top: 0;">Your Event Proposal is Ready</h2>
                        
                        <p>Dear <strong>%s</strong>,</p>
                        
                        <p>We are pleased to present your proposal for the <strong>%s</strong> event at AICC.</p>
                        
                        <div style="background: white; padding: 20px; border-radius: 8px; border: 1px solid #e5e7eb; margin: 20px 0;">
                            <h3 style="margin-top: 0; color: #4f46e5;">📋 Proposal Summary</h3>
                            <p><strong>Event:</strong> %s</p>
                            <p><strong>Date:</strong> %s</p>
                            <p><strong>Venue:</strong> %s</p>
                            <p><strong>Price:</strong> ETB %,d</p>
                        </div>
                        
                        <div style="text-align: center; margin: 30px 0;">
                            <a href="%s/client/proposals/%d/accept" 
                               style="display: inline-block; padding: 14px 32px; margin: 5px; border-radius: 8px; font-weight: bold; text-decoration: none; background: #22c55e; color: white;">
                                ✅ Accept Proposal
                            </a>
                            <a href="%s/client/proposals/%d/reject" 
                               style="display: inline-block; padding: 14px 32px; margin: 5px; border-radius: 8px; font-weight: bold; text-decoration: none; background: #ef4444; color: white;">
                                ❌ Decline
                            </a>
                        </div>
                        
                        <p style="text-align: center;">
                            <a href="%s/client/inquiries/%d" style="color: #4f46e5;">View full details →</a>
                        </p>
                        
                        <div style="background: #fef3c7; padding: 12px; border-radius: 6px; margin-top: 20px;">
                            <p style="margin: 0; font-size: 14px;"><strong>Terms:</strong> %s</p>
                        </div>
                    </div>
                    
                    <div style="background: #1f2937; color: #9ca3af; padding: 15px; border-radius: 0 0 10px 10px; text-align: center; font-size: 12px;">
                        <p style="margin: 0;">AICC Event Management Team</p>
                        <p style="margin: 5px 0 0 0;">Addis International Convention Center</p>
                    </div>
                </body>
                </html>
                """,
                inquiry.getClientName(),
                (inquiry.getEventName() != null ? inquiry.getEventName() : inquiry.getEventType()),
                (inquiry.getEventName() != null ? inquiry.getEventName() : inquiry.getEventType()),
                inquiry.getEventDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                venue,
                price,
                baseUrl, inquiry.getId(),
                baseUrl, inquiry.getId(),
                baseUrl, inquiry.getId(),
                terms
        );

        sendHtmlEmail(clientEmail, subject, htmlBody);
    }

    /**
     * 3. Proposal Accepted → Coordinator gets notified
     */
    /** Notifies the coordinator when the client accepts a proposal. */
    public void sendProposalAcceptedNotification(Inquiry inquiry, String coordinatorEmail) {
        String subject = "✅ Proposal Accepted: " + (inquiry.getEventName() != null ? inquiry.getEventName() : inquiry.getEventType());

        String body = String.format("""
                Hello Coordinator,

                The client has accepted the proposal for the %s event.

                ─────────────────────────────────────
                Client: %s
                Date: %s
                Expected Attendees: %d
                ─────────────────────────────────────

                Proceed to create the event:
                %s/coordinator/inquiries/%d

                AICC Event Management System
                """,
                (inquiry.getEventName() != null ? inquiry.getEventName() : inquiry.getEventType()),
                inquiry.getClientName(),
                inquiry.getEventDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                inquiry.getExpectedAttendees(),
                baseUrl,
                inquiry.getId()
        );

        sendEmail(coordinatorEmail, subject, body);
    }

    /** Forwards a client's proposal change request to the coordinator. */
    public void sendProposalChangeRequestedNotification(Inquiry inquiry, String coordinatorEmail) {
        String subject = "✏️ Proposal change requested: " + (inquiry.getEventName() != null ? inquiry.getEventName() : inquiry.getEventType());
        String body = String.format("""
                Hello Coordinator,

                The client requested changes to the proposal for inquiry %d.

                Client: %s
                Event type: %s
                Date: %s
                Requirements and feedback: %s

                Review and revise the proposal: %s/coordinator/inquiries/%d

                AICC Event Management System
                """,
                inquiry.getId(), inquiry.getClientName(), (inquiry.getEventName() != null ? inquiry.getEventName() : inquiry.getEventType()),
                inquiry.getEventDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                inquiry.getRequirements() == null ? "None specified" : inquiry.getRequirements(),
                baseUrl, inquiry.getId());
        sendEmail(coordinatorEmail, subject, body);
    }

    /**
     * 4. Event Created → Vendors get assignment notifications
     */
    /** Notifies a vendor that an event assignment is awaiting its response. */
    public void sendVendorAssignmentNotification(VendorAssignment assignment) {
        Vendor vendor = assignment.getVendor();
        Event event = assignment.getEvent();

        String subject = "🔔 New Assignment: " + event.getName();

        // The template has nine placeholders. The "Service:" line in the details
        // block needs its own argument: without it every later argument shifts up
        // one position and the %d for attendees receives baseUrl, throwing
        // IllegalFormatConversionException at runtime.
        String body = String.format("""
                Hello %s,

                You have been assigned to provide %s services for the following event:

                ─────────────────────────────────────
                Event: %s
                Service: %s
                Date: %s
                Client: %s
                Expected Attendees: %d
                ─────────────────────────────────────

                Please login to accept or decline this assignment:
                %s/vendor/assignments/%d

                If you have any questions, please contact the AICC coordination team.

                Best regards,
                AICC Event Management
                """,
                assignment.getVendorName(),
                assignment.getServiceCategory().replace("_", " ").toUpperCase(),
                event.getName(),
                assignment.getServiceCategory().replace("_", " ").toUpperCase(),
                event.getInquiry().getEventDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                event.getInquiry().getClientName(),
                event.getInquiry().getExpectedAttendees(),
                baseUrl,
                assignment.getId()
        );

        sendEmail(vendor != null ? vendor.getEmail() : null, subject, body);
    }

    /**
     * 5 & 6. Assignment Accepted/Declined → Coordinator gets notified
     */
    /** Reports a vendor's acceptance or decline to the event coordinator. */
    public void sendVendorResponseNotification(VendorAssignment assignment) {
        Event event = assignment.getEvent();
        String coordinatorEmail = "coordinator@aicc.et";

        boolean accepted = assignment.getStatus().name().equals("ACCEPTED");
        String status = accepted ? "Accepted" : "Declined";
        String icon = accepted ? "✅" : "❌";

        String subject = String.format("%s Vendor %s Assignment: %s", icon, status, event.getName());

        String body = String.format("""
                Hello Coordinator,

                Vendor %s has %s the assignment for:

                ─────────────────────────────────────
                Event: %s
                Service: %s
                %s
                ─────────────────────────────────────

                View assignment details:
                %s/coordinator/assignments/%d

                AICC Event Management System
                """,
                assignment.getVendorName(),
                status.toLowerCase(),
                event.getName(),
                assignment.getServiceCategory().replace("_", " "),
                assignment.getDeclineReason() != null ?
                        "Decline Reason: " + assignment.getDeclineReason() : "",
                baseUrl,
                assignment.getId()
        );

        sendEmail(coordinatorEmail, subject, body);
    }

    /**
     * 7. Pending Assignment Reminder → Vendor gets reminder
     */
    /** Reminds a vendor while its assignment offer remains pending. */
    public void sendPendingAssignmentReminder(VendorAssignment assignment) {
        Vendor vendor = assignment.getVendor();

        String subject = "⏰ REMINDER: Assignment Pending Response";

        String body = String.format("""
                Hello %s,

                This is a friendly reminder that you have a pending assignment requiring your response:

                ─────────────────────────────────────
                Event: %s
                Service: %s
                Date: %s
                ─────────────────────────────────────

                Please respond as soon as possible:
                %s/vendor/assignments/%d

                AICC Event Management
                """,
                assignment.getVendorName(),
                assignment.getEvent().getName(),
                assignment.getServiceCategory().replace("_", " "),
                assignment.getEvent().getInquiry().getEventDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                baseUrl,
                assignment.getId()
        );

        sendEmail(vendor != null ? vendor.getEmail() : null, subject, body);
    }

    /**
     * 8. Event Confirmed → Client & Vendors get notified
     */
    /** Notifies event participants when vendor sourcing confirms the event. */
    public void sendEventConfirmedNotification(Event event) {
        Inquiry inquiry = event.getInquiry();

        String subject = "🎉 Your Event is Confirmed: " + event.getName();

        String body = String.format("""
                Hello %s,

                We are pleased to confirm your event at AICC!

                ─────────────────────────────────────
                Event: %s
                Date: %s
                Venue: %s
                Expected Attendees: %d
                ─────────────────────────────────────

                All vendors have been confirmed. You will receive a final checklist closer to the event date.

                Login to view event details:
                %s/client/events/%d

                Best regards,
                AICC Event Management Team
                """,
                inquiry.getClientName(),
                event.getName(),
                inquiry.getEventDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                event.getVenue() != null ? event.getVenue() : "TBD",
                inquiry.getExpectedAttendees(),
                baseUrl,
                event.getId()
        );

        // In production, send to client's actual email
        sendEmail("client@example.com", subject, body);
    }

    /**
     * 9. Event Completed → Client gets feedback request
     */
    /** Sends completion notices after the event lifecycle closes. */
    public void sendEventCompletedNotification(Event event) {
        Inquiry inquiry = event.getInquiry();

        String subject = "⭐ Event Completed: How Did We Do?";

        String body = String.format("""
                Hello %s,

                We hope your event at AICC was a great success!

                ─────────────────────────────────────
                Event: %s
                Date: %s
                ─────────────────────────────────────

                We would appreciate your feedback on the vendors who provided services.
                Please take a moment to rate your experience:

                %s/client/events/%d

                Thank you for choosing AICC. We look forward to hosting your future events!

                Best regards,
                AICC Event Management Team
                """,
                inquiry.getClientName(),
                event.getName(),
                inquiry.getEventDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                baseUrl,
                event.getId()
        );

        sendEmail("client@example.com", subject, body);
    }

    // ============ CORE SEND METHOD ============

    /**
     * Send an email. If email is disabled, logs it for demo purposes.
     * If recipientOverride is set, sends to that address instead (for testing).
     */
    private void sendEmail(String to, String subject, String body) {
        sendEmail(to, subject, body, null, true);
    }

    private void sendEmail(String to, String subject, String body, String htmlBody, boolean allowRecipientOverride) {
        if (to == null || to.isEmpty()) {
            log.warn("No email address provided. Skipping email: {}", subject);
            return;
        }

        // For testing: override recipient if configured
        String actualRecipient = (allowRecipientOverride && recipientOverride != null && !recipientOverride.isEmpty())
                ? recipientOverride : to;

        // Log the email regardless
        String logEntry = String.format("TO: %s | SUBJECT: %s", actualRecipient, subject);
        recordDelivery("ATTEMPTING", actualRecipient, subject);
        log.info("📧 {}", logEntry);

        if (!emailEnabled) {
            recordDelivery("DISABLED", actualRecipient, subject);
            log.info("Email disabled. Would have sent: {}", subject);
            return;
        }

        if (sendThroughEmailApi(actualRecipient, subject, body, htmlBody)) return;
        if (!smtpAvailable(actualRecipient, subject)) return;

        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromEmail);
            message.setTo(actualRecipient);
            message.setSubject(subject);
            message.setText(body);

            mailSender.send(message);
            recordDelivery("ACCEPTED_BY_MAIL_SERVER", actualRecipient, subject);
            log.info("Email sent successfully to: {}", actualRecipient);

        } catch (MailException e) {
            recordDelivery(e instanceof MailAuthenticationException ? "FAILED_AUTHENTICATION" : "FAILED_DELIVERY",
                    actualRecipient, subject);
            log.error("Failed to send email to {}: {}", actualRecipient, e.getMessage());
        }
    }

    // ============ HTML EMAIL SUPPORT ============

    /**
     * Send an HTML email with rich formatting.
     * Falls back to plain text if HTML sending fails.
     */
    private void sendHtmlEmail(String to, String subject, String htmlBody) {
        if (to == null || to.isEmpty()) {
            log.warn("No email address provided. Skipping HTML email: {}", subject);
            return;
        }

        String actualRecipient = (recipientOverride != null && !recipientOverride.isEmpty())
                ? recipientOverride : to;

        String logEntry = String.format("TO: %s | SUBJECT: %s | TYPE: HTML", actualRecipient, subject);
        recordDelivery("ATTEMPTING", actualRecipient, subject);
        log.info("📧 {}", logEntry);

        if (!emailEnabled) {
            recordDelivery("DISABLED", actualRecipient, subject);
            log.info("Email disabled. Would have sent HTML: {}", subject);
            return;
        }

        if (sendThroughEmailApi(actualRecipient, subject, null, htmlBody)) return;
        if (!smtpAvailable(actualRecipient, subject)) return;

        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(fromEmail);
            helper.setTo(actualRecipient);
            helper.setSubject(subject);
            helper.setText(htmlBody, true); // true = isHtml

            mailSender.send(message);
            recordDelivery("ACCEPTED_BY_MAIL_SERVER", actualRecipient, subject);
            log.info("HTML email sent successfully to: {}", actualRecipient);

        } catch (MessagingException e) {
            recordDelivery("FAILED_MESSAGE_CREATION", actualRecipient, subject);
            log.error("Failed to create HTML email to {}: {}", actualRecipient, e.getMessage());
            // Fallback to plain text
            sendEmail(to, subject, "Please view this email in an HTML-capable client.");
        } catch (MailException e) {
            recordDelivery(e instanceof MailAuthenticationException ? "FAILED_AUTHENTICATION" : "FAILED_DELIVERY",
                    actualRecipient, subject);
            log.error("Failed to send HTML email to {}: {}", actualRecipient, e.getMessage());
        }
    }

    private boolean smtpAvailable(String recipient, String subject) {
        if (mailSender != null) return true;
        recordDelivery("FAILED_DELIVERY", recipient, subject);
        log.warn("No email transport configured for '{}'", subject);
        return false;
    }

    // ============ TESTING / DEMO SUPPORT ============

    /**
     * Get the email log for testing/demo purposes.
     */

    private void recordDelivery(String status, String recipient, String subject) {
        String entry = java.time.Instant.now() + " | " + status + " | TO: " + recipient + " | SUBJECT: " + subject;
        synchronized (emailLog) {
            emailLog.add(entry);
            while (emailLog.size() > 200) emailLog.remove(0);
        }
    }

    public List<String> getEmailLog() {
        synchronized (emailLog) {
            return List.copyOf(emailLog);
        }
    }

    /**
     * Clear the email log.
     */
    public void clearEmailLog() {
        emailLog.clear();
    }

    /**
     * Check if email is enabled.
     */
    public boolean isEmailEnabled() {
        return emailEnabled;
    }
}
