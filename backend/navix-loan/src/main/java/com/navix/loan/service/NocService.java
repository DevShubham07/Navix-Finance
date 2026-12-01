package com.navix.loan.service;

import com.navix.common.collections.CollectionCaseDirectory;
import com.navix.common.exception.BusinessException;
import com.navix.common.notification.event.LoanNocIssuedEvent;
import com.navix.loan.domain.LoanStatus;
import com.navix.loan.domain.PaymentStatus;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.entity.Loan;
import com.navix.loan.entity.MandateDebit;
import com.navix.loan.payu.PayuOrder;
import com.navix.loan.payu.PayuOrderRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import com.navix.loan.repository.LoanRepository;
import com.navix.loan.repository.MandateDebitRepository;
import com.navix.loan.repository.PaymentRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The NOC (No Objection Certificate — or, for a settled loan, the Settlement Closure Letter) after
 * closure: when it may be sent, whether every payment has reconciled, and the dispatch itself.
 *
 * <p><b>Timing.</b> {@link RepaymentService#recomputeOutstanding} stamps {@code loan.noc_due_on} when
 * the loan closes: {@link #DELAY_DAYS} after the later of the closing day and the day it actually
 * closed (an ADMIN can backdate a closing payment, which must not skip the wait). The daily
 * {@code NocDispatchScheduler} sends every due loan whose checks pass, and retries a held loan each
 * day until they do.
 *
 * <p><b>Reconciliation</b> ({@link #holdReason}): the loan is still CLOSED, the penalty- and
 * settlement-aware balance is 0, and no money on it is still unresolved — no repayment awaiting the
 * Accountant, no PayU checkout still open or awaiting review, no NACH debit in flight or awaiting its
 * reconcile pass, no collections payment awaiting the Head or the Accountant, and no approved
 * settlement below what was actually paid. The same checks
 * gate the download, so the certificate never states "no dues" while any of that is open.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class NocService {

    /** The NOC goes out from the second day after closure (closed on the 1st → sent on the 3rd). */
    public static final int DELAY_DAYS = 2;

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static final EnumSet<PayuOrder.Status> PAYU_OPEN =
            EnumSet.of(PayuOrder.Status.INITIATED, PayuOrder.Status.PENDING);

    /** In flight, or FAILED_TECHNICAL — the reconcile pass still has to learn how it ended. */
    private static final EnumSet<MandateDebit.Status> DEBIT_UNRESOLVED = EnumSet.of(
            MandateDebit.Status.SCHEDULED, MandateDebit.Status.IN_PROGRESS, MandateDebit.Status.FAILED_TECHNICAL);

    /** Why a closed loan's NOC is held back; {@link #message} is what the borrower and staff read. */
    public enum HoldReason {
        NOT_CLOSED("The certificate is available once the loan is closed"),
        BALANCE_DUE("An amount is still due on this loan"),
        PAYMENT_PENDING_VERIFICATION("A payment on this loan is still being verified"),
        PAYU_PAYMENT_OPEN("An online payment on this loan is still being confirmed"),
        PAYU_REVIEW_OPEN("An online payment on this loan is under review"),
        DEBIT_IN_FLIGHT("An auto-debit on this loan is still being processed"),
        COLLECTION_PAYMENT_PENDING("A payment collected on this loan is still being verified"),
        /**
         * An approved settlement below what was actually paid: the settlement letters would state a
         * figure the payments contradict (e.g. the waiver keyed in as the settlement amount).
         */
        SETTLEMENT_NEEDS_REVIEW("The settlement amount on this loan is under review");

        private final String message;

        HoldReason(String message) {
            this.message = message;
        }

        public String message() {
            return message;
        }
    }

    private final LoanRepository loanRepository;
    private final LoanApplicationRepository applicationRepository;
    private final PaymentRepository paymentRepository;
    private final PayuOrderRepository payuOrderRepository;
    private final MandateDebitRepository mandateDebitRepository;
    private final CollectionCaseDirectory collectionCaseDirectory;
    private final RepaymentService repaymentService;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * The first day the NOC may be sent for a loan closing now: {@link #DELAY_DAYS} after the later
     * of its closing day and today (IST).
     */
    public static LocalDate dueOn(LocalDate closedOn, LocalDate today) {
        LocalDate from = closedOn == null || closedOn.isBefore(today) ? today : closedOn;
        return from.plusDays(DELAY_DAYS);
    }

    /** Empty when the loan's NOC may be issued; otherwise the first check that fails. */
    @Transactional(readOnly = true)
    public Optional<HoldReason> holdReason(Loan loan) {
        if (loan.getStatus() != LoanStatus.CLOSED) {
            return Optional.of(HoldReason.NOT_CLOSED);
        }
        Optional<HoldReason> inFlight = moneyInFlight(loan.getId());
        if (inFlight.isPresent()) {
            return inFlight;
        }
        var balance = repaymentService.outstandingBreakdownAsOf(loan, null);
        if (balance.settledAmountPaise() != null && balance.verifiedPaise() > balance.settledAmountPaise()) {
            return Optional.of(HoldReason.SETTLEMENT_NEEDS_REVIEW);
        }
        if (balance.outstandingPaise() > 0L) {
            return Optional.of(HoldReason.BALANCE_DUE);
        }
        return Optional.empty();
    }

    /**
     * Money on the loan that has not reached its final state yet — a repayment awaiting the
     * Accountant, a PayU checkout still open or awaiting review, a NACH debit in flight or awaiting
     * its reconcile pass, or a collections payment awaiting the Head or the Accountant. Independent of
     * the loan's status, so it also guards closing an open loan at the amount already paid
     * (settle-at-paid): any of these could still land and change "what was paid".
     */
    @Transactional(readOnly = true)
    public Optional<HoldReason> moneyInFlight(Long id) {
        if (paymentRepository.existsByLoanIdAndStatus(id, PaymentStatus.PENDING_VERIFICATION)) {
            return Optional.of(HoldReason.PAYMENT_PENDING_VERIFICATION);
        }
        if (payuOrderRepository.existsByLoanIdAndStatusIn(id, PAYU_OPEN)) {
            return Optional.of(HoldReason.PAYU_PAYMENT_OPEN);
        }
        if (payuOrderRepository.existsUnresolvedReviewForLoan(id)) {
            return Optional.of(HoldReason.PAYU_REVIEW_OPEN);
        }
        if (mandateDebitRepository.existsByLoanIdAndStatusIn(id, DEBIT_UNRESOLVED)) {
            return Optional.of(HoldReason.DEBIT_IN_FLIGHT);
        }
        if (collectionCaseDirectory.hasPendingPayment(id)) {
            return Optional.of(HoldReason.COLLECTION_PAYMENT_PENDING);
        }
        return Optional.empty();
    }

    /**
     * Guard for the NOC / settlement closure letter download: refuses with {@code LOAN_NOT_CLOSED}
     * for an open loan and {@code NOC_NOT_READY} while a reconciliation check fails.
     */
    @Transactional(readOnly = true)
    public void requireIssuable(Loan loan) {
        holdReason(loan).ifPresent(reason -> {
            throw new BusinessException(reason == HoldReason.NOT_CLOSED ? "LOAN_NOT_CLOSED" : "NOC_NOT_READY",
                    reason == HoldReason.NOT_CLOSED ? reason.message()
                            : reason.message() + ". Your certificate will be available once it is reconciled.");
        });
    }

    /** Loan ids whose NOC is due by {@code today} and not yet sent, oldest first. */
    @Transactional(readOnly = true)
    public List<Long> dueLoanIds(LocalDate today) {
        return loanRepository.findByStatusAndNocSentAtIsNullAndNocDueOnLessThanEqualOrderByNocDueOnAscIdAsc(
                LoanStatus.CLOSED, today).stream().map(Loan::getId).toList();
    }

    /** What {@link #dispatch} did with one loan. */
    public enum Outcome { SENT, HELD, SKIPPED }

    /**
     * Send one loan's NOC if it is due and every check passes: stamps {@code noc_sent_at} (a guarded
     * UPDATE, so it can only ever be sent once) and publishes {@link LoanNocIssuedEvent}, which the
     * notification listener turns into the e-mail after this commits. A failing check records its
     * reason on the loan instead, and the next day's pass tries again.
     */
    @Transactional
    public Outcome dispatch(Long loanId, LocalDate today) {
        Loan loan = loanRepository.findById(loanId).orElse(null);
        if (loan == null || loan.getNocSentAt() != null || loan.getNocDueOn() == null
                || loan.getNocDueOn().isAfter(today)) {
            return Outcome.SKIPPED;
        }
        Optional<HoldReason> hold = holdReason(loan);
        if (hold.isPresent()) {
            if (!hold.get().name().equals(loan.getNocHoldReason())) {
                loanRepository.markNocHeld(loanId, hold.get().name());
            }
            log.info("NOC held loanId={} reason={}", loanId, hold.get());
            return Outcome.HELD;
        }
        boolean settled = repaymentService.approvedSettlementAmount(loanId).isPresent();
        Long applicationId = applicationRepository.findByLoanId(loanId).map(LoanApplication::getId).orElse(null);
        if (loanRepository.markNocSent(loanId, Instant.now()) == 0) {
            return Outcome.SKIPPED; // sent by a concurrent pass
        }
        eventPublisher.publishEvent(new LoanNocIssuedEvent(loanId, loan.getCustomerId(), applicationId,
                settled, Instant.now()));
        return Outcome.SENT;
    }

    /** Today in IST — the calendar the closing day and the due day are kept in. */
    public static LocalDate today() {
        return LocalDate.now(IST);
    }
}
