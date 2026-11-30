package com.navix.loan.entity;

import com.navix.common.entity.BaseAuditEntity;
import com.navix.loan.domain.LoanStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A disbursed (or in-flight) loan.
 *
 * <p>Single-repayment product: the borrower repays {@code totalRepayable}
 * on the due date (aligned to their salary credit). Money math is computed
 * by {@code LoanMath}.
 *
 * TODO: extend audit fields via {@link BaseAuditEntity} (createdBy/at, etc.)
 * and add maker-checker / disbursement linkage.
 */
@Entity
@Table(name = "loan")
@Getter
@Setter
@NoArgsConstructor
public class Loan extends BaseAuditEntity {

    /** Customer / borrower reference (FK to IAM user); the loan originates
     *  from that customer's approved {@code LoanApplication}. */
    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    /** Sanctioned principal, in paise. */
    @Column(name = "principal", nullable = false)
    private Long principal;

    /** Up-front processing fee (10% of principal), in paise. */
    @Column(name = "processing_fee")
    private Long processingFee;

    /** GST charged on the processing fee (18% of the fee), in paise. */
    @Column(name = "gst")
    private Long gst;

    /** Net amount actually credited to the borrower, in paise. */
    @Column(name = "net_disbursed")
    private Long netDisbursed;

    /** Daily interest rate (1%/day) — a rate, not an amount. */
    @Column(name = "daily_interest_rate", precision = 6, scale = 4)
    private BigDecimal dailyInterestRate;

    /** Date the loan was disbursed. */
    @Column(name = "disbursed_on")
    private LocalDate disbursedOn;

    /** Single-repayment due date (aligned to salary credit day). */
    @Column(name = "due_date")
    private LocalDate dueDate;

    /**
     * Penalty-free days after the due date (interest still accrues over them). Frozen per loan at
     * disbursal from {@code LoanMath.SALARY_GRACE_DAYS}; loans disbursed before V91 carry 1 (V90/V91). The Java default
     * is 1 too, so a {@code new Loan()} in a test prices like a legacy loan — only
     * {@code LoanService.disburse} stamps the current policy.
     */
    @Column(name = "grace_days", nullable = false)
    private int graceDays = 1;

    /**
     * Days the 2%/day late penalty accrues for at most (V110). Frozen per loan at disbursal from
     * {@code LoanMath.LATE_PENALTY_CAP_DAYS} (90); loans already overdue or closed when V110 ran keep 30.
     * The Java default is the legacy 30, like {@link #graceDays}, so only {@code LoanService.disburse}
     * stamps the current policy.
     */
    @Column(name = "penalty_cap_days", nullable = false)
    private int penaltyCapDays = 30;

    /** Repayment discount taken off the processing fee at disbursal (V95); 0 when none. Informational. */
    @Column(name = "fee_discount_paise", nullable = false)
    private long feeDiscountPaise = 0L;

    /** Total amount repayable on the due date (principal + interest), in paise. */
    @Column(name = "total_repayable")
    private Long totalRepayable;

    /** Current outstanding amount (scheduled-to-due less verified payments), in paise. */
    @Column(name = "outstanding")
    private Long outstanding;

    /** Current loan status. */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private LoanStatus status;

    /** Bank/UPI transaction reference for the outgoing disbursal (captured at release). */
    @Column(name = "disbursal_txn_ref", length = 64)
    private String disbursalTxnRef;

    /**
     * The day the loan actually reached CLOSED/REPAID (the paid-on date of the closing verified
     * payment, or {@code dueDate} when no verified payment is on record). Null while the loan is
     * still open. {@link com.navix.loan.service.RepaymentService#outstandingBreakdownAsOf} clamps its
     * working date to this so a long-closed loan doesn't keep accruing phantom late penalty against
     * {@code LocalDate.now()}.
     */
    @Column(name = "closed_on")
    private LocalDate closedOn;

    /**
     * The first day the NOC may be e-mailed (V106): the closing day — or, for a backdated closing
     * payment, the day it actually closed — plus {@link com.navix.loan.service.NocService#DELAY_DAYS}.
     * Null for a loan closed before V106 (never auto-sent) and for one still open.
     */
    @Column(name = "noc_due_on")
    private LocalDate nocDueOn;

    /** When the NOC e-mail was dispatched (V106); null until then. */
    @Column(name = "noc_sent_at")
    private java.time.Instant nocSentAt;

    /** Why the last NOC pass held it back ({@code NocService.HoldReason}); null when nothing holds it. */
    @Column(name = "noc_hold_reason", length = 40)
    private String nocHoldReason;

    /**
     * Effective status on read: an ACTIVE loan past its due date reads as OVERDUE. This is computed,
     * not persisted (the stored column stays ACTIVE until a collection case flips it to
     * IN_COLLECTIONS) — collectible queries already include both ACTIVE and OVERDUE.
     */
    public LoanStatus effectiveStatus(LocalDate asOf) {
        if (status == LoanStatus.ACTIVE && dueDate != null && asOf != null && asOf.isAfter(dueDate)) {
            return LoanStatus.OVERDUE;
        }
        return status;
    }
}
