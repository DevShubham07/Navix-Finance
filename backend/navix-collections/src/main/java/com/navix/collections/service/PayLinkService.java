package com.navix.collections.service;

import com.navix.collections.entity.CollectionCase;
import com.navix.collections.entity.CollectionStageEvent;
import com.navix.collections.repository.CollectionStageEventRepository;
import com.navix.common.collections.CollectionStage;
import com.navix.common.exception.BusinessException;
import com.navix.common.loan.LoanDirectory;
import com.navix.common.loan.LoanSummary;
import com.navix.common.notification.event.PaymentReminderEvent;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Send pay link": nudges the borrower of a case to pay through the EXISTING approved reminder
 * ({@code PAYMENT_OVERDUE}, or {@code PAYMENT_DUE_SOON} before the due date) by publishing the same
 * {@link PaymentReminderEvent} the daily scheduler does, with the live penalty-aware outstanding. No new
 * SMS/WhatsApp template exists (DLT/Meta-locked). Compliance: only 08:00-19:00 IST, and once per case
 * per IST day (read off the case trail).
 */
@Service
@RequiredArgsConstructor
public class PayLinkService {

    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final LocalTime OPENS = LocalTime.of(8, 0);
    static final LocalTime CLOSES = LocalTime.of(19, 0);
    static final int PAY_LINK_LOCK = 7101;
    private static final Set<String> LIVE = Set.of("ACTIVE", "OVERDUE", "IN_COLLECTIONS");

    private final CollectionsService collectionsService;
    private final LoanDirectory loanDirectory;
    private final DpdCalculator dpdCalculator;
    private final CollectionStageEventRepository stageEvents;
    private final ApplicationEventPublisher eventPublisher;

    /** Injectable so tests can pin the time. */
    private Clock clock = Clock.system(IST);

    void setClock(Clock clock) {
        this.clock = clock;
    }

    public record PayLinkResult(long outstandingPaise, boolean overdue, int days) {
    }

    @Transactional
    public PayLinkResult send(UUID caseId) {
        CurrentActor actor = ActorContext.get();
        String role = actor == null ? null : actor.role();
        if (role == null || (!CollectionStage.DESK_ROLES.contains(role) && !"ADMIN".equals(role))) {
            throw new BusinessException("FORBIDDEN_ROLE",
                    "This action requires a Collection or Recovery role, or ADMIN");
        }
        LocalTime now = clock.instant().atZone(IST).toLocalTime();
        if (now.isBefore(OPENS) || !now.isBefore(CLOSES)) {
            throw new BusinessException("OUTSIDE_CONTACT_HOURS",
                    "Payment links can only be sent between 08:00 and 19:00 IST");
        }
        collectionsService.assertCaseActionable(caseId); // CASE_NOT_ASSIGNED / agency reach / stage
        CollectionCase c = collectionsService.getCase(caseId);
        LoanSummary loan = c.getLoanId() == null ? null : loanDirectory.findLoan(c.getLoanId()).orElse(null);
        if (loan == null || loan.status() == null || !LIVE.contains(loan.status())
                || loan.outstandingPaise() == null || loan.outstandingPaise() <= 0) {
            throw new BusinessException("LOAN_NOT_PAYABLE", "This loan has nothing outstanding to collect");
        }
        Instant dayStart = LocalDate.now(clock.withZone(IST)).atStartOfDay(IST).toInstant();
        stageEvents.lockDailyCap(PAY_LINK_LOCK, caseId.toString()); // two clicks can't both pass the cap
        if (stageEvents.existsByCaseIdAndActionAndCreatedAtGreaterThanEqual(
                caseId, CollectionStageEvent.PAY_LINK_SENT, dayStart)) {
            throw new BusinessException("PAY_LINK_RATE_LIMIT", "A payment link was already sent for this case today");
        }
        LocalDate today = LocalDate.now(clock.withZone(IST));
        int dpd = loan.dueDate() == null ? 0 : dpdCalculator.daysPastDue(loan.dueDate(), today);
        boolean overdue = dpd > 0;
        int days = overdue ? dpd : loan.dueDate() == null ? 0
                : (int) java.time.temporal.ChronoUnit.DAYS.between(today, loan.dueDate());
        collectionsService.recordCaseEvent(c, CollectionStageEvent.PAY_LINK_SENT,
                overdue ? "Overdue reminder with pay link" : "Due reminder with pay link", null, null);
        eventPublisher.publishEvent(new PaymentReminderEvent(
                loan.loanId(), loan.customerId(), overdue, loan.outstandingPaise(), days));
        return new PayLinkResult(loan.outstandingPaise(), overdue, days);
    }
}
