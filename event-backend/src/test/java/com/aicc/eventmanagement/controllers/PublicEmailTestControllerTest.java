package com.aicc.eventmanagement.controllers;

import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.services.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class PublicEmailTestControllerTest {

    private EmailService emailService;
    private UserRepository userRepository;
    private PublicEmailTestController controller;

    @BeforeEach
    void setup() {
        emailService = mock(EmailService.class);
        userRepository = mock(UserRepository.class);
        when(emailService.isEmailEnabled()).thenReturn(true);
        controller = new PublicEmailTestController(emailService, userRepository);
        ReflectionTestUtils.setField(controller, "publicTestEnabled", true);
    }

    @Test
    void onlyAttemptsMailForAnActiveRegisteredAccountAndKeepsResponseGeneric() {
        var user = User.builder().id(12L).email("registered@example.test").isActive(true).build();
        when(userRepository.findByEmailIgnoreCase("registered@example.test")).thenReturn(Optional.of(user));

        var registered = controller.sendTestEmail(
                new PublicEmailTestController.TestEmailRequest("registered@example.test"));
        var unknown = controller.sendTestEmail(
                new PublicEmailTestController.TestEmailRequest("unknown@example.test"));

        assertThat(registered.getStatusCode().value()).isEqualTo(202);
        assertThat(unknown.getStatusCode()).isEqualTo(registered.getStatusCode());
        assertThat(unknown.getBody()).isEqualTo(registered.getBody());
        verify(emailService).sendTestEmail("registered@example.test");
        verify(userRepository).findByEmailIgnoreCase("unknown@example.test");
    }

    @Test
    void rejectsRequestsWhenPublicTestingIsDisabled() {
        ReflectionTestUtils.setField(controller, "publicTestEnabled", false);

        var response = controller.sendTestEmail(
                new PublicEmailTestController.TestEmailRequest("registered@example.test"));

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        verifyNoInteractions(userRepository);
        verify(emailService, never()).sendTestEmail(anyString());
    }

    @Test
    void limitsRepeatedRequestsToTheSameRegisteredAccount() {
        var user = User.builder().id(12L).email("registered@example.test").isActive(true).build();
        when(userRepository.findByEmailIgnoreCase("registered@example.test")).thenReturn(Optional.of(user));
        var request = new PublicEmailTestController.TestEmailRequest("registered@example.test");

        var first = controller.sendTestEmail(request);
        var second = controller.sendTestEmail(request);

        assertThat(first.getStatusCode().value()).isEqualTo(202);
        assertThat(second.getStatusCode().value()).isEqualTo(202);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        verify(emailService, times(1)).sendTestEmail("registered@example.test");
    }
}
