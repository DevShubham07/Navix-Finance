package com.navix.common.notification.event;

import java.time.Instant;

/**
 * A closed loan's NOC passed every reconciliation check and is due to the borrower (published by
 * {@code NocService} from the daily NOC sweep). {@code settled} = the loan closed on an approved
 * settlement, so the document is the Settlement Closure Letter rather than the NOC. The listener
 * renders the PDF and e-mails it.
 */
public record LoanNocIssuedEvent(Long loanId, Long customerId, Long applicationId, boolean settled, Instant at) {
}
