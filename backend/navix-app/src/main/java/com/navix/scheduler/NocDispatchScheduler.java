package com.navix.scheduler;

import com.navix.common.featureflag.FeatureFlagService;
import com.navix.loan.service.NocService;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Daily NOC sweep: e-mails the NOC (or, for a settled loan, the Settlement Closure Letter) to every
 * borrower whose loan closed at least {@link NocService#DELAY_DAYS} days ago and whose payments have
 * all reconciled. A loan held back by a check stays queued and is retried on every later run, so a
 * missed day (downtime, a payment still with the Accountant) is caught up without any backfill.
 *
 * <p>Kill switch: flag {@code noc-auto-send} (missing row ⇒ on). Each loan is its own transaction in
 * {@link NocService#dispatch}, so one failure never stops the pass. <b>Single instance only</b>, like
 * every scheduler here (see SchedulingConfig).
 */
@Component
public class NocDispatchScheduler {

    private static final Logger log = LoggerFactory.getLogger(NocDispatchScheduler.class);

    static final String FLAG = "noc-auto-send";

    private final NocService nocService;
    private final FeatureFlagService featureFlags;

    public NocDispatchScheduler(NocService nocService, FeatureFlagService featureFlags) {
        this.nocService = nocService;
        this.featureFlags = featureFlags;
    }

    /** 11:00 IST (zone pinned — ECS runs UTC), after the 10:00 NACH reconcile pass has run. */
    @Scheduled(cron = "${navix.noc.cron:0 0 11 * * *}", zone = "Asia/Kolkata")
    public void sweep() {
        if (!featureFlags.isEnabled(FLAG, true)) {
            return;
        }
        run(NocService.today());
    }

    void run(LocalDate today) {
        int sent = 0;
        int held = 0;
        for (Long loanId : nocService.dueLoanIds(today)) {
            try {
                switch (nocService.dispatch(loanId, today)) {
                    case SENT -> sent++;
                    case HELD -> held++;
                    case SKIPPED -> { }
                }
            } catch (RuntimeException e) {
                log.warn("NOC dispatch failed loanId={}: {}", loanId, e.getMessage());
            }
        }
        log.info("NOC sweep: {} sent, {} held for reconciliation", sent, held);
    }
}
