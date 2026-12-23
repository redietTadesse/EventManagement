package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.entities.User;
import com.aicc.eventmanagement.entities.Vendor;
import com.aicc.eventmanagement.entities.VendorApplication;
import com.aicc.eventmanagement.enums.Role;
import com.aicc.eventmanagement.enums.VendorApplicationStatus;
import com.aicc.eventmanagement.payload.VendorApplyRequest;
import com.aicc.eventmanagement.repositories.UserRepository;
import com.aicc.eventmanagement.repositories.VendorApplicationRepository;
import com.aicc.eventmanagement.repositories.VendorRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VendorApplicationServiceTest {

    @Mock private VendorApplicationRepository applications;
    @Mock private UserRepository users;
    @Mock private VendorRepository vendors;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private NotificationService notifications;
    @Mock private ApplicationEventPublisher events;
    @InjectMocks private VendorApplicationService service;

    @Test
    void submitStoresOnlyTheFaydaVerificationTime() {
        Instant verifiedAt = Instant.parse("2026-12-20T10:00:00Z");
        when(users.existsByEmail("applicant@example.test")).thenReturn(false);
        when(applications.existsByEmailIgnoreCaseAndStatus("applicant@example.test", VendorApplicationStatus.PENDING))
                .thenReturn(false);
        when(applications.save(any(VendorApplication.class))).thenAnswer(invocation -> invocation.getArgument(0));

        VendorApplication saved = service.submit(request(), verifiedAt);

        assertThat(saved.getFaydaSandboxVerifiedAt()).isEqualTo(verifiedAt);
        assertThat(saved.getPasswordHash()).isNull();
        assertThat(saved.getEmailVerificationTokenHash()).hasSize(64);
        verify(applications).save(any(VendorApplication.class));
    }

    @Test
    void approvalKeepsTheVendorPasswordAndEmailsTheSignInLink() {
        Instant verifiedAt = Instant.parse("2026-12-20T10:00:00Z");
        VendorApplication application = VendorApplication.builder()
                .id(12L)
                .companyName("Example Services")
                .contactPerson("Applicant")
                .email("applicant@example.test")
                .phone("0911000000")
                .serviceCategory("av")
                .description("Audio and video services")
                .username("applicant")
                .passwordHash("hashed-password")
                .status(VendorApplicationStatus.PENDING)
                .faydaSandboxVerifiedAt(verifiedAt)
                .emailVerifiedAt(verifiedAt)
                .build();
        when(applications.findByIdForUpdate(12L)).thenReturn(Optional.of(application));
        when(users.existsByEmail("applicant@example.test")).thenReturn(false);
        when(users.existsByUsername("applicant")).thenReturn(false);
        when(users.findByUsername("reviewer")).thenReturn(Optional.empty());
        when(users.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(applications.save(any(VendorApplication.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(vendors.save(any(Vendor.class))).thenAnswer(invocation -> invocation.getArgument(0));

        VendorApplication approved = service.approve(12L, null, true, "reviewer");

        ArgumentCaptor<User> savedUser = ArgumentCaptor.forClass(User.class);
        verify(users).save(savedUser.capture());
        assertThat(savedUser.getValue().getFaydaSandboxVerifiedAt()).isEqualTo(verifiedAt);
        assertThat(savedUser.getValue().getPasswordHash()).isEqualTo("hashed-password");
        assertThat(approved.getDocumentsVerifiedAt()).isNotNull();
        verify(events).publishEvent(new NotificationService.EmailRequested("applicant@example.test",
                "Your vendor application was approved",
                "Your vendor account is ready. Your username is applicant. Sign in with the password you chose when you verified your email.",
                "/login/vendor", true));
    }

    @Test
    void approvalWithoutInPersonDocumentConfirmationIsRefused() {
        assertThatThrownBy(() -> service.approve(12L, null, false, "reviewer"))
                .isInstanceOf(com.aicc.eventmanagement.exceptions.BusinessException.class)
                .hasMessageContaining("documents in person");
        verifyNoInteractions(applications, users, vendors);
    }

    private VendorApplyRequest request() {
        VendorApplyRequest request = new VendorApplyRequest();
        request.setCompanyName("Example Services");
        request.setContactPerson("Applicant");
        request.setEmail("applicant@example.test");
        request.setPhone("0911000000");
        request.setServiceCategory("av");
        request.setPassword("password");
        request.setDescription("Audio and video services");
        return request;
    }
}
