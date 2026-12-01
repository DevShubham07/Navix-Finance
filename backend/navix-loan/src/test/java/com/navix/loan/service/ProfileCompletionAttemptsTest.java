package com.navix.loan.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.common.exception.BusinessException;
import com.navix.loan.domain.ApplicationStatus;
import com.navix.loan.entity.ApplicationEvent;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.repository.ApplicationEventRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProfileCompletionAttemptsTest {

    @Mock private ApplicationEventRepository eventRepo;
    @Mock private LoanApplicationRepository applicationRepo;

    private LoanApplication app(long id) {
        LoanApplication a = new LoanApplication();
        a.setId(id);
        a.setCustomerId(7L);
        a.setStatus(ApplicationStatus.CLOSED);
        return a;
    }

    @Test
    void fiveAttemptsADayAreAllowedAndTheSixthIsRefused() {
        var attempts = new ProfileCompletionAttempts(eventRepo, applicationRepo);
        when(applicationRepo.findByCustomerId(7L)).thenReturn(List.of(app(10L), app(11L)));
        when(eventRepo.countByApplicationIdInAndActionAndAtAfter(eq(List.of(10L, 11L)), eq("AADHAAR_ATTEMPT"), any()))
                .thenReturn(4L);
        attempts.acquire(7L, "7", "BORROWER", null);
        ArgumentCaptor<ApplicationEvent> ev = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventRepo).save(ev.capture());
        org.assertj.core.api.Assertions.assertThat(ev.getValue().getApplicationId()).isEqualTo(11L);

        when(eventRepo.countByApplicationIdInAndActionAndAtAfter(any(), any(), any())).thenReturn(5L);
        assertThatThrownBy(() -> attempts.acquire(7L, "7", "BORROWER", null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "TOO_MANY_ATTEMPTS");
        verify(eventRepo, org.mockito.Mockito.times(1)).save(any());
    }
}
