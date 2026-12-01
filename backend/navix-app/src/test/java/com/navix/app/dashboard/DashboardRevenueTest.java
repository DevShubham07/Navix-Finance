package com.navix.app.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.navix.loan.service.RepaymentService.OutstandingBreakdown;
import org.junit.jupiter.api.Test;

/**
 * Revenue Performance books a closed loan's interest and penalty only as far as the borrower
 * actually paid above the principal — the processing fee (taken upfront) is the only revenue before
 * closure, and a settlement waiver is never revenue.
 */
class DashboardRevenueTest {

    /** ₹10,000 principal, ₹2,700 interest and ₹1,000 penalty accrued, {@code paid} verified. */
    private static OutstandingBreakdown closed(long paid, Long settled) {
        return new OutstandingBreakdown(0L, 270_000L, 100_000L, paid, settled, 27, 5);
    }

    @Test
    void fullyRepaidLoanBooksAllInterestAndPenalty() {
        assertThat(DashboardService.earnedOnClosure(1_000_000L, closed(1_370_000L, null)))
                .containsExactly(270_000L, 100_000L);
    }

    @Test
    void settledLoanBooksOnlyWhatWasPaidAboveThePrincipalInterestFirst() {
        // Settled at ₹11,000: ₹1,000 above principal → ₹1,000 interest, no penalty.
        assertThat(DashboardService.earnedOnClosure(1_000_000L, closed(1_100_000L, 1_100_000L)))
                .containsExactly(100_000L, 0L);
        // Settled at ₹13,000: interest in full, ₹300 of the penalty.
        assertThat(DashboardService.earnedOnClosure(1_000_000L, closed(1_300_000L, 1_300_000L)))
                .containsExactly(270_000L, 30_000L);
    }

    @Test
    void loanSettledBelowThePrincipalBooksNothingBeyondTheFee() {
        // Paid ₹8,000 of ₹10,000 and closed at the amount paid.
        assertThat(DashboardService.earnedOnClosure(1_000_000L, closed(800_000L, 800_000L)))
                .containsExactly(0L, 0L);
    }

    @Test
    void anOverpaymentIsNotRevenue() {
        assertThat(DashboardService.earnedOnClosure(1_000_000L, closed(1_500_000L, null)))
                .containsExactly(270_000L, 100_000L);
    }
}
