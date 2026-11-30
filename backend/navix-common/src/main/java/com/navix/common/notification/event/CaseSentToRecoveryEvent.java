package com.navix.common.notification.event;

import java.time.Instant;
import java.util.UUID;

/** Published when the Collection Head (or ADMIN) sends a case to Recovery — the agency's new work. */
public record CaseSentToRecoveryEvent(
        UUID caseId,
        Long loanId,
        Long customerId,
        int dpd,
        Instant at) {
}
