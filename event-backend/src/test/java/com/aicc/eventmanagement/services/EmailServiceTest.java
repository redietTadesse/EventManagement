
package com.aicc.eventmanagement.services;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class EmailServiceTest {
    private RecordingMailSender sender;
    private EmailService service;

    @BeforeEach
    void setup() {
        sender = new RecordingMailSender();
        service = new EmailService(sender);
        ReflectionTestUtils.setField(service, "emailEnabled", true);
        ReflectionTestUtils.setField(service, "fromEmail", "sender@example.test");
        ReflectionTestUtils.setField(service, "frontendUrl", "https://events.example.test/");
        ReflectionTestUtils.setField(service, "recipientOverride", "");
    }

    private void send() {
        service.sendWorkflowNotification(new NotificationService.EmailRequested(
                "client@example.test", "Proposal ready", "Review your proposal.", "/client/inquiries/7"));
    }

    @Test
    void submitsTheWorkflowToTheIntendedRecipientWithAWorkingFrontendLink() {
        send();
        assertThat(sender.message.getTo()).containsExactly("client@example.test");
        assertThat(sender.message.getText()).contains("https://events.example.test/client/inquiries/7");
        assertThat(service.getEmailLog()).anyMatch(line -> line.contains("ACCEPTED_BY_MAIL_SERVER"));
    }

    @Test
    void sendsTestEmailToTheRequestedRecipient() {
        ReflectionTestUtils.setField(service, "smtpOnly", true);
        ReflectionTestUtils.setField(service, "resendApiKey", "fixture-key");
        ReflectionTestUtils.setField(service, "recipientOverride", "override@example.test");
        service.sendTestEmail("another@example.test");

        assertThat(sender.message.getTo()).containsExactly("another@example.test");
        assertThat(sender.message.getSubject()).isEqualTo("AICC email delivery test");
        assertThat(service.getEmailLog()).anyMatch(line -> line.contains("TO: another@example.test")
                && line.contains("ACCEPTED_BY_MAIL_SERVER"));
    }

    @Test
    void authenticationFailureIsVisibleAndNeverReportedAsSent() {
        sender.failure = new MailAuthenticationException("sensitive server response");
        send();
        assertThat(service.getEmailLog()).anyMatch(line -> line.contains("FAILED_AUTHENTICATION"))
                .noneMatch(line -> line.contains("ACCEPTED_BY_MAIL_SERVER") || line.contains("sensitive server response"));
    }

    @Test
    void resendDeliveryRetriesRateLimitsAndSendsTheWorkflowEmail() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(service, "emailApi", builder.build());
        ReflectionTestUtils.setField(service, "resendApiKey", "fixture-key");
        String endpoint = "https://api.resend.com/emails";
        server.expect(requestTo(endpoint)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer fixture-key"))
                .andExpect(jsonPath("$.to[0]").value("client@example.test"))
                .andExpect(jsonPath("$.from").value("sender@example.test"))
                .andExpect(jsonPath("$.subject").value(org.hamcrest.Matchers.startsWith("Proposal ready")))
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.containsString(
                        "https://events.example.test/client/inquiries/7")))
                .andExpect(jsonPath("$.html").value(org.hamcrest.Matchers.containsString(">Proposal ready</h1>")))
                .andExpect(jsonPath("$.html").value(org.hamcrest.Matchers.containsString(
                        "href=\"https://events.example.test/client/inquiries/7\"")))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo(endpoint)).andRespond(withStatus(HttpStatus.CREATED));

        send();

        server.verify();
        assertThat(sender.message).isNull();
        assertThat(service.getEmailLog()).anyMatch(line -> line.contains("ACCEPTED_BY_MAIL_SERVER"));
    }

    @Test
    void resendUsesTheDemoRecipientOverrideAndReportsProviderRejection() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(service, "emailApi", builder.build());
        ReflectionTestUtils.setField(service, "resendApiKey", "fixture-key");
        ReflectionTestUtils.setField(service, "recipientOverride", "delivered@resend.dev");
        server.expect(requestTo("https://api.resend.com/emails"))
                .andExpect(jsonPath("$.to[0]").value("delivered@resend.dev"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        send();

        server.verify();
        assertThat(sender.message).isNull();
        assertThat(service.getEmailLog()).anyMatch(line -> line.contains("FAILED_AUTHENTICATION"))
                .noneMatch(line -> line.contains("ACCEPTED_BY_MAIL_SERVER"));
    }

    @Test
    void accountSecurityEmailsUseTheAccountAddressEvenInDemoMode() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(service, "emailApi", builder.build());
        ReflectionTestUtils.setField(service, "resendApiKey", "fixture-key");
        ReflectionTestUtils.setField(service, "recipientOverride", "delivered@resend.dev");
        server.expect(requestTo("https://api.resend.com/emails"))
                .andExpect(jsonPath("$.to[0]").value("client@example.test"))
                .andExpect(jsonPath("$.html").value(org.hamcrest.Matchers.containsString(
                        "href=\"https://events.example.test/reset-password#token=fixture\"")))
                .andExpect(jsonPath("$.html").value(org.hamcrest.Matchers.containsString(">Choose your password</a>")))
                .andRespond(withStatus(HttpStatus.CREATED));

        service.sendWorkflowNotification(new NotificationService.EmailRequested(
                "client@example.test", "Reset your AICC password", "Use this link to reset your password.",
                "/reset-password#token=fixture", true));

        server.verify();
        assertThat(sender.message).isNull();
        assertThat(service.getEmailLog()).anyMatch(line -> line.contains("ACCEPTED_BY_MAIL_SERVER"))
                .noneMatch(line -> line.contains("#token=") || line.contains("delivered@resend.dev"));
    }

    @Test
    void networkFailureIsVisibleAndDisabledDeliveryNeverCallsTheMailServer() {
        sender.failure = new MailSendException("unreachable");
        send();
        assertThat(service.getEmailLog()).anyMatch(line -> line.contains("FAILED_DELIVERY"));
        sender.message = null;
        service.clearEmailLog();
        ReflectionTestUtils.setField(service, "emailEnabled", false);
        send();
        assertThat(sender.message).isNull();
        assertThat(service.getEmailLog()).anyMatch(line -> line.contains("DISABLED"))
                .noneMatch(line -> line.contains("ACCEPTED_BY_MAIL_SERVER"));
    }

    private static class RecordingMailSender extends JavaMailSenderImpl {
        private SimpleMailMessage message;
        private MailException failure;

        @Override
        public void send(SimpleMailMessage message) {
            this.message = message;
            if (failure != null) throw failure;
        }
    }
}
