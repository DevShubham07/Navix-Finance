package com.navix.loan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.common.collections.CollectionCaseDirectory;
import com.navix.common.exception.BusinessException;
import com.navix.common.notification.event.LoanNocIssuedEvent;
import com.navix.loan.domain.LoanStatus;
import com.navix.loan.domain.PaymentStatus;
import com.navix.loan.entity.Loan;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.payu.PayuOrderRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import com.navix.loan.repository.LoanRepository;
import com.navix.loan.repository.MandateDebitRepository;
import com.navix.loan.repository.PaymentRepository;
import com.navix.loan.service.NocService.HoldReason;
import com.navix.loan.service.NocService.Outcome;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class NocServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    @Mock private LoanRepository loanRepository;
    @Mock private LoanApplicationRepository applicationRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private PayuOrderRepository payuOrderRepository;
    @Mock private MandateDebitRepository mandateDebitRepository;
    @Mock private CollectionCaseDirectory collectionCaseDirectory;
    @Mock private RepaymentService repaymentService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @InjectMocks private NocService service;

    private Loan loan;

    @BeforeEach
    void setUp() {
        loan = new Loan();
        loan.setId(41L);
        loan.setCustomerId(7L);
        loan.setStatus(LoanStatus.CLOSED);
        loan.setClosedOn(LocalDate.of(2026, 12, 1));
        loan.setNocDueOn(LocalDate.of(2026, 12, 3));
        lenient().when(repaymentService.outstandingBreakdownAsOf(loan, null))
                .thenReturn(new RepaymentService.OutstandingBreakdown(0L, 0L, 0L, 1_040_000L, null, 30, 0));
    }

    @Test
    void dueOnIsTheSecondDayAfterClosure() {
        assertThat(NocService.dueOn(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1)))
                .isEqualTo(LocalDate.of(2026, 12, 3));
        // A backdated closing payment counts from the day the loan actually closed.
        assertThat(NocService.dueOn(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 12, 1)))
                .isEqualTo(LocalDate.of(2026, 12, 3));
    }

    @Test
    void aReconciledClosedLoanHasNoHold() {
        assertThat(service.holdReason(loan)).isEmpty();
    }

    @Test
    void eachUnreconciledPaymentHoldsTheNoc() {
        when(paymentRepository.existsByLoanIdAndStatus(41L, PaymentStatus.PENDING_VERIFICATION)).thenReturn(true);
        assertThat(service.holdReason(loan)).contains(HoldReason.PAYMENT_PENDING_VERIFICATION);

        when(paymentRepository.existsByLoanIdAndStatus(41L, PaymentStatus.PENDING_VERIFICATION)).thenReturn(false);
        when(payuOrderRepository.existsByLoanIdAndStatusIn(eq(41L), any())).thenReturn(true);
        assertThat(service.holdReason(loan)).contains(HoldReason.PAYU_PAYMENT_OPEN);

        when(payuOrderRepository.existsByLoanIdAndStatusIn(eq(41L), any())).thenReturn(false);
        when(payuOrderRepository.existsUnresolvedReviewForLoan(41L)).thenReturn(true);
        assertThat(service.holdReason(loan)).contains(HoldReason.PAYU_REVIEW_OPEN);

        when(payuOrderRepository.existsUnresolvedReviewForLoan(41L)).thenReturn(false);
        when(mandateDebitRepository.existsByLoanIdAndStatusIn(eq(41L), any())).thenReturn(true);
        assertThat(service.holdReason(loan)).contains(HoldReason.DEBIT_IN_FLIGHT);

        when(mandateDebitRepository.existsByLoanIdAndStatusIn(eq(41L), any())).thenReturn(false);
        when(collectionCaseDirectory.hasPendingPayment(41L)).thenReturn(true);
        assertThat(service.holdReason(loan)).contains(HoldReason.COLLECTION_PAYMENT_PENDING);

        when(collectionCaseDirectory.hasPendingPayment(41L)).thenReturn(false);
        when(repaymentService.outstandingBreakdownAsOf(loan, null))
                .thenReturn(new RepaymentService.OutstandingBreakdown(500L, 0L, 0L, 1_000_000L, null, 30, 0));
        assertThat(service.holdReason(loan)).contains(HoldReason.BALANCE_DUE);

        // Paid more than the approved settlement (the waiver keyed in as the amount): held for review.
        when(repaymentService.outstandingBreakdownAsOf(loan, null))
                .thenReturn(new RepaymentService.OutstandingBreakdown(0L, 0L, 0L, 1_030_000L, 200_000L, 30, 0));
        assertThat(service.holdReason(loan)).contains(HoldReason.SETTLEMENT_NEEDS_REVIEW);

        // Paid exactly the settlement: issuable.
        when(repaymentService.outstandingBreakdownAsOf(loan, null))
                .thenReturn(new RepaymentService.OutstandingBreakdown(0L, 0L, 0L, 3_050_000L, 3_050_000L, 30, 0));
        assertThat(service.holdReason(loan)).isEmpty();
    }

    @Test
    void downloadIsRefusedUntilClosedAndReconciled() {
        loan.setStatus(LoanStatus.ACTIVE);
        assertThatThrownBy(() -> service.requireIssuable(loan))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("LOAN_NOT_CLOSED");

        loan.setStatus(LoanStatus.CLOSED);
        when(paymentRepository.existsByLoanIdAndStatus(41L, PaymentStatus.PENDING_VERIFICATION)).thenReturn(true);
        assertThatThrownBy(() -> service.requireIssuable(loan))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("NOC_NOT_READY");
    }

    @Test
    void dispatchSendsOnceAndPublishesTheEvent() {
        when(loanRepository.findById(41L)).thenReturn(Optional.of(loan));
        when(repaymentService.approvedSettlementAmount(41L)).thenReturn(Optional.of(900_000L));
        LoanApplication app = new LoanApplication();
        app.setId(900L);
        when(applicationRepository.findByLoanId(41L)).thenReturn(Optional.of(app));
        when(loanRepository.markNocSent(eq(41L), any())).thenReturn(1);

        assertThat(service.dispatch(41L, TODAY)).isEqualTo(Outcome.SENT);

        ArgumentCaptor<LoanNocIssuedEvent> event = ArgumentCaptor.forClass(LoanNocIssuedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().loanId()).isEqualTo(41L);
        assertThat(event.getValue().applicationId()).isEqualTo(900L);
        assertThat(event.getValue().settled()).isTrue();
    }

    @Test
    void aConcurrentSendPublishesNothing() {
        when(loanRepository.findById(41L)).thenReturn(Optional.of(loan));
        when(repaymentService.approvedSettlementAmount(41L)).thenReturn(Optional.empty());
        when(applicationRepository.findByLoanId(41L)).thenReturn(Optional.empty());
        when(loanRepository.markNocSent(eq(41L), any())).thenReturn(0);

        assertThat(service.dispatch(41L, TODAY)).isEqualTo(Outcome.SKIPPED);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void dispatchHoldsAndRecordsWhyWhileAPaymentIsUnreconciled() {
        when(loanRepository.findById(41L)).thenReturn(Optional.of(loan));
        when(paymentRepository.existsByLoanIdAndStatus(41L, PaymentStatus.PENDING_VERIFICATION)).thenReturn(true);

        assertThat(service.dispatch(41L, TODAY)).isEqualTo(Outcome.HELD);

        verify(loanRepository).markNocHeld(41L, "PAYMENT_PENDING_VERIFICATION");
        verify(loanRepository, never()).markNocSent(any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void dispatchSkipsALoanNotYetDueOrAlreadySent() {
        when(loanRepository.findById(41L)).thenReturn(Optional.of(loan));
        assertThat(service.dispatch(41L, TODAY.minusDays(1))).isEqualTo(Outcome.SKIPPED);

        loan.setNocSentAt(java.time.Instant.now());
        assertThat(service.dispatch(41L, TODAY)).isEqualTo(Outcome.SKIPPED);
        verify(eventPublisher, never()).publishEvent(any());
    }
}
