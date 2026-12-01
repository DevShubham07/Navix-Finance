package com.navix.common.notification.event;

/** Published when a complaint is logged (borrower or staff); IN_APP to Admin + Collection Heads. No PII beyond ids. */
public record ComplaintRaisedEvent(Long complaintId, String ticketNo, Long customerId, Long loanId, String category) {
}
