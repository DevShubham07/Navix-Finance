package com.navix.loan.service;

import com.navix.common.exception.BusinessException;
import com.navix.loan.entity.ApplicationEvent;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.repository.ApplicationEventRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Throttle for the borrower's Aadhaar-completion endpoint: {@value #MAX} attempts (failed or not) per
 * customer per 24 hours, counted from {@code AADHAAR_ATTEMPT} audit rows. A bean of its own with
 * {@code REQUIRES_NEW}, like {@link PennyDropGuard}: a rejected attempt rolls the caller's transaction
 * back, and the strike has to outlive it. The row carries no number — only who and when.
 */
@Component
@RequiredArgsConstructor
public class ProfileCompletionAttempts {

    static final int MAX = 5;
    static final String ACTION = "AADHAAR_ATTEMPT";

    private final ApplicationEventRepository eventRepo;
    private final LoanApplicationRepository applicationRepo;

    /** Advisory-lock key space (two-int form, apart from the single-bigint mandate locks). */
    static final int LOCK_SPACE = 7103;

    /** Count this attempt, or refuse with TOO_MANY_ATTEMPTS when the day's allowance is spent. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void acquire(Long customerId, String actorId, String actorRole, String actingRole) {
        List<LoanApplication> apps = applicationRepo.findByCustomerId(customerId);
        if (apps.isEmpty()) {
            return;
        }
        eventRepo.lockAttempts(LOCK_SPACE, String.valueOf(customerId)); // parallel requests can't all pass
        List<Long> ids = apps.stream().map(LoanApplication::getId).toList();
        long used = eventRepo.countByApplicationIdInAndActionAndAtAfter(
                ids, ACTION, Instant.now().minus(Duration.ofHours(24)));
        if (used >= MAX) {
            throw new BusinessException("TOO_MANY_ATTEMPTS",
                    "Too many attempts. Please try again tomorrow or contact support.");
        }
        LoanApplication latest = apps.stream().max(java.util.Comparator.comparing(LoanApplication::getId)).get();
        ApplicationEvent e = new ApplicationEvent();
        e.setApplicationId(latest.getId());
        e.setFromStatus(latest.getStatus());
        e.setToStatus(latest.getStatus());
        e.setActorId(actorId);
        e.setActorRole(actorRole);
        e.setActingRole(actingRole);
        e.setAction(ACTION);
        e.setAt(Instant.now());
        eventRepo.save(e);
    }
}
