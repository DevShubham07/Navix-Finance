package com.navix.collections.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.collections.entity.CollectionCase;
import com.navix.collections.entity.CollectionStageEvent;
import com.navix.collections.repository.CollectionStageEventRepository;
import com.navix.common.exception.BusinessException;
import com.navix.common.loan.LoanDirectory;
import com.navix.common.loan.LoanSummary;
import com.navix.common.notification.event.PaymentReminderEvent;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class PayLinkServiceTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Mock
    private CollectionsService collectionsService;
    @Mock
    private LoanDirectory loanDirectory;
    @Mock
    private CollectionStageEventRepository stageEvents;
    @Mock
    private ApplicationEventPublisher events;

    private PayLinkService service;
    private final UUID caseId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new PayLinkService(collectionsService, loanDirectory, new DpdCalculator(), stageEvents, events);
        at(10, 0);
        ActorContext.set(new CurrentActor("8", "Arjun", "COLLECTION_HEAD"));
    }

    @AfterEach
    void tearDown() {
        ActorContext.clear();
    }

    private void at(int h, int m) {
        service.setClock(Clock.fixed(ZonedDateTime.of(2026, 12, 1, h, m, 0, 0, IST).toInstant(), IST));
    }

    private void liveLoan(String status, long outstanding, int dueOffsetDays) {
        CollectionCase c = new CollectionCase();
        c.setId(caseId);
        c.setLoanId(2L);
        when(collectionsService.getCase(caseId)).thenReturn(c);
        LocalDate due = LocalDate.of(2026, 12, 1).plusDays(dueOffsetDays);
        when(loanDirectory.findLoan(2L)).thenReturn(Optional.of(new LoanSummary(2L, 7L, 1L, status,
                800_000L, 705_600L, 1_040_000L, outstanding, due.minusDays(30), due,
                "Asha", "ABXXXXX34F", "9876543210", "Acme", "SALARIED", 3_200_000L, "HDFC", false)));
    }

    @Test
    void sendsTheExistingOverdueReminderWithLiveFiguresAndRecordsTheTrail() {
        liveLoan("OVERDUE", 1_300_000L, -3);
        var result = service.send(caseId);

        ArgumentCaptor<Object> ev = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(ev.capture());
        PaymentReminderEvent e = (PaymentReminderEvent) ev.getValue();
        assertThat(e.overdue()).isTrue();
        assertThat(e.days()).isEqualTo(3);
        assertThat(e.outstandingPaise()).isEqualTo(1_300_000L);
        assertThat(e.customerId()).isEqualTo(7L);
        assertThat(result.overdue()).isTrue();
        verify(collectionsService).recordCaseEvent(any(), org.mockito.ArgumentMatchers.eq(CollectionStageEvent.PAY_LINK_SENT),
                anyString(), any(), any());
    }

    @Test
    void notYetDueUsesTheDueSoonReminder() {
        liveLoan("ACTIVE", 1_000_000L, 4);
        var result = service.send(caseId);
        assertThat(result.overdue()).isFalse();
        assertThat(result.days()).isEqualTo(4);
    }

    @Test
    void contactHoursAreEightToSevenIstWithTheEndExclusive() {
        at(7, 59);
        assertThatThrownBy(() -> service.send(caseId)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("OUTSIDE_CONTACT_HOURS");
        at(19, 0);
        assertThatThrownBy(() -> service.send(caseId)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("OUTSIDE_CONTACT_HOURS");
        verify(events, never()).publishEvent(any(Object.class));

        liveLoan("OVERDUE", 100L, -1);
        at(8, 0);
        service.send(caseId); // 08:00 sharp is allowed
        verify(events).publishEvent(any(Object.class));
    }

    @Test
    void aSecondSendTheSameDayIsRefused() {
        liveLoan("OVERDUE", 100L, -1);
        when(stageEvents.existsByCaseIdAndActionAndCreatedAtGreaterThanEqual(
                org.mockito.ArgumentMatchers.eq(caseId), org.mockito.ArgumentMatchers.eq("PAY_LINK_SENT"), any()))
                .thenReturn(true);
        assertThatThrownBy(() -> service.send(caseId)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("PAY_LINK_RATE_LIMIT");
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void anExecutiveNotOnTheCaseIsRefused() {
        ActorContext.set(new CurrentActor("9", "Sana", "COLLECTION_EXECUTIVE"));
        doThrow(new BusinessException("CASE_NOT_ASSIGNED", "no")).when(collectionsService).assertCaseActionable(caseId);
        assertThatThrownBy(() -> service.send(caseId)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("CASE_NOT_ASSIGNED");
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void aDsaAndAClosedLoanAreRefused() {
        ActorContext.set(new CurrentActor("3", "Dee", "DSA"));
        assertThatThrownBy(() -> service.send(caseId)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("FORBIDDEN_ROLE");

        ActorContext.set(new CurrentActor("8", "Arjun", "COLLECTION_HEAD"));
        liveLoan("CLOSED", 0L, -5);
        assertThatThrownBy(() -> service.send(caseId)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("LOAN_NOT_PAYABLE");
    }
}
