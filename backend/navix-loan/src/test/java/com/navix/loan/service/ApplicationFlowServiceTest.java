package com.navix.loan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.common.exception.BusinessException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.staff.StaffDirectory;
import com.navix.common.staff.StaffSummary;
import com.navix.loan.domain.ApplicationStatus;
import com.navix.loan.domain.LoanStatus;
import com.navix.loan.domain.PaymentStatus;
import com.navix.loan.dto.ApplicationDtos.EventView;
import com.navix.loan.entity.CustomerProfile;
import com.navix.loan.entity.ApplicationDocument;
import com.navix.loan.entity.ApplicationEvent;
import com.navix.loan.entity.ApplicationRejection;
import com.navix.loan.entity.ApplicationVerification;
import com.navix.loan.entity.Loan;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.entity.Payment;
import com.navix.loan.repository.CustomerProfileRepository;
import com.navix.loan.repository.ApplicationEventRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import com.navix.loan.repository.LoanRepository;
import com.navix.loan.repository.PaymentRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ApplicationFlowServiceTest {

    /** Nearest salary day (from {@code preferred} downwards, wrapping) whose projected due date today is not a Sunday. */
    static int weekdayDay(int preferred) {
        LoanMath math = new LoanMath();
        for (int i = 0; i < 31; i++) {
            int d = ((preferred - 1 - i + 31) % 31) + 1;
            if (!LoanMath.isSunday(math.dueDateFromSalary(LocalDate.now(), d))) {
                return d;
            }
        }
        throw new IllegalStateException("no weekday salary day");
    }

    /** A salary day whose projected due date today is a Sunday (one always exists across days 1-31). */
    static int sundayDay() {
        LoanMath math = new LoanMath();
        for (int d = 1; d <= 31; d++) {
            if (LoanMath.isSunday(math.dueDateFromSalary(LocalDate.now(), d))) {
                return d;
            }
        }
        throw new IllegalStateException("no Sunday salary day");
    }

    @Mock
    private LoanApplicationRepository applicationRepository;
    @Mock
    private ApplicationEventRepository eventRepository;
    @Mock
    private LoanService loanService;
    @Mock
    private StaffDirectory staffDirectory;
    @Mock
    private LoanRepository loanRepository;
    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private CustomerProfileRepository profileRepository;
    @Mock
    private com.navix.loan.repository.ApplicationRejectionRepository rejectionRepository;
    @Mock
    private com.navix.loan.repository.ApplicationDocumentRepository documentRepository;
    @Mock
    private com.navix.common.risk.RiskPort riskPort;
    @Mock
    private ReferralService referralService;
    @Mock
    private DsaCommissionService dsaCommissionService;
    @Mock
    private com.navix.loan.repository.ApplicationVerificationRepository verificationRepository;
    @Mock
    private com.navix.loan.repository.ApplicationReferenceRepository referenceRepository;
    @Mock
    private com.navix.loan.repository.CustomerLimitOverrideRepository limitOverrideRepository;
    @Mock
    private com.navix.common.featureflag.FeatureFlagService featureFlags;
    @Mock
    private MandateService mandateService;
    @Mock
    private com.navix.loan.repository.ReapplyAllowanceRepository allowanceRepository;
    @Mock
    private CustomerBlocklistKeys blocklistKeys;
    @Mock
    private com.navix.common.blocklist.BlocklistMirror blocklistMirror;
    @Mock
    private com.navix.loan.repository.RepaymentDiscountOfferRepository offerRepository;
    @Mock
    private ProfileCompletionService profileCompletion;

    private ApplicationFlowService flow;
    private final com.navix.loan.bre.BreRuleService bre = com.navix.loan.bre.BreTestSupport.defaults();
    private final List<ApplicationEvent> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        flow = new ApplicationFlowService(applicationRepository, eventRepository,
                new EligibilityService(applicationRepository, limitOverrideRepository, riskPort),
                loanService, staffDirectory,
                loanRepository, paymentRepository, profileRepository, rejectionRepository,
                documentRepository, verificationRepository, referenceRepository, new LoanMath(),
                event -> {}, referralService, dsaCommissionService, featureFlags, mandateService,
                new RepaymentDiscountOffers(offerRepository, loanRepository, paymentRepository),
                allowanceRepository, blocklistKeys, blocklistMirror, bre, profileCompletion);
        // Old cases need the Aadhaar number / structured address before a reborrow (V114); complete unless a test says so.
        lenient().when(profileCompletion.status(any()))
                .thenReturn(new ProfileCompletionService.Status(false, false, null));
        // Applications are open unless a test closes them (strict stubs reject a bare other-flag stub).
        lenient().when(featureFlags.isEnabled(IntakeSwitchService.FLAG, false)).thenReturn(false);
        // Default: assignee passes activation gating; negative case overrides below.
        lenient().when(staffDirectory.isActiveWithRole(any(), any())).thenReturn(true);
        lenient().when(applicationRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(eventRepository.save(any())).thenAnswer(i -> {
            events.add(i.getArgument(0));
            return i.getArgument(0);
        });
        lenient().when(eventRepository.findByApplicationIdOrderByAtAsc(any())).thenReturn(events);
    }

    @AfterEach
    void clearActor() {
        ActorContext.clear();
    }

    private void actor(String id, String role) {
        ActorContext.set(new CurrentActor(id, id, role));
    }

    private LoanApplication appAt(ApplicationStatus status) {
        LoanApplication app = new LoanApplication();
        app.setId(1L);
        app.setCustomerId(7L);
        app.setAmountRequested(1_000_000L);
        app.setStatus(status);
        lenient().when(applicationRepository.findById(1L)).thenReturn(Optional.of(app));
        return app;
    }

    @Test
    void autoReject_recordsTheReasonAndStartsTheCoolingOffWindow() {
        LoanApplication app = appAt(ApplicationStatus.DRAFT);
        actor("7", "BORROWER");
        CustomerProfile p = new CustomerProfile();
        p.setMobile("9876543210");
        when(profileRepository.findByApplicationId(1L)).thenReturn(Optional.of(p));

        LoanApplication out = flow.autoReject(app.getId(), ApplicationRejection.SELF_EMPLOYED,
                "Declared self-employed at intake", ApplicationFlowService.SELF_EMPLOYED_BLOCK_DAYS);

        assertThat(out.getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        ArgumentCaptor<ApplicationRejection> saved = ArgumentCaptor.forClass(ApplicationRejection.class);
        verify(rejectionRepository).save(saved.capture());
        assertThat(saved.getValue().getReasonCode()).isEqualTo(ApplicationRejection.SELF_EMPLOYED);
        assertThat(saved.getValue().getMobile()).isEqualTo("9876543210");
        assertThat(saved.getValue().getBlockedUntil())
                .isAfter(Instant.now().plus(Duration.ofDays(89)));
    }

    @Test
    void blockedMobile_cannotStartANewApplication() {
        actor("7", "BORROWER");
        CustomerProfile prior = new CustomerProfile();
        prior.setApplicationId(1L);
        prior.setMobile("9876543210");
        LoanApplication rejected = new LoanApplication();
        rejected.setId(1L);
        rejected.setCustomerId(7L);
        rejected.setStatus(ApplicationStatus.REJECTED);
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(rejected));
        when(profileRepository.findByApplicationId(1L)).thenReturn(Optional.of(prior));
        ApplicationRejection block = new ApplicationRejection();
        block.setBlockedUntil(Instant.now().plus(Duration.ofDays(90)));
        when(rejectionRepository.findFirstByMobileAndBlockedUntilAfterOrderByBlockedUntilDesc(
                eq("9876543210"), any())).thenReturn(Optional.of(block));

        // Re-answering the employment question must not get them back in.
        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("not eligible");
    }

    /** A staff block (CustomerService.block, year 9999) has no date to promise the borrower. */
    @Test
    void staffBlockedMobile_isToldToContactSupportNotADate() {
        actor("7", "BORROWER");
        CustomerProfile prior = new CustomerProfile();
        prior.setApplicationId(1L);
        prior.setMobile("9876543210");
        LoanApplication closed = new LoanApplication();
        closed.setId(1L);
        closed.setCustomerId(7L);
        closed.setStatus(ApplicationStatus.CLOSED);
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(profileRepository.findByApplicationId(1L)).thenReturn(Optional.of(prior));
        ApplicationRejection block = new ApplicationRejection();
        block.setReasonCode(ApplicationRejection.BLOCKED_BY_STAFF);
        block.setBlockedUntil(ApplicationRejection.INDEFINITE);
        when(rejectionRepository.findFirstByMobileAndBlockedUntilAfterOrderByBlockedUntilDesc(
                eq("9876543210"), any())).thenReturn(Optional.of(block));

        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NOT_ELIGIBLE")
                .hasMessage("Your account is not eligible for new loans. Please contact support.");
    }

    /** A staff block is held on the customer id too, so a corrected mobile does not lift it. */
    @Test
    void staffBlockOnTheCustomerIdHoldsEvenWhenTheMobileOnFileHasNoBlock() {
        actor("7", "BORROWER");
        ApplicationRejection block = new ApplicationRejection();
        block.setReasonCode(ApplicationRejection.BLOCKED_BY_STAFF);
        block.setBlockedUntil(ApplicationRejection.INDEFINITE);
        when(rejectionRepository.findFirstByCustomerIdAndReasonCodeAndBlockedUntilAfter(
                eq(7L), eq(ApplicationRejection.BLOCKED_BY_STAFF), any())).thenReturn(Optional.of(block));

        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NOT_ELIGIBLE")
                .hasMessage("Your account is not eligible for new loans. Please contact support.");
    }

    /** The blocklist page is the same block: an ADMIN entry on any identifier stops a new application. */
    @Test
    void aBlocklistEntryOnAnyIdentifierStopsANewApplication() {
        actor("7", "BORROWER");
        var keys = List.of(com.navix.common.blocklist.BlocklistKey.of("PAN", "ABCDE1234F"));
        when(blocklistKeys.forCustomer(7L)).thenReturn(keys);
        when(blocklistMirror.firstActiveMatch(keys)).thenReturn(Optional.of("PAN"));

        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NOT_ELIGIBLE")
                // never says which identifier matched
                .hasMessage("Your account is not eligible for new loans. Please contact support.");
        verify(applicationRepository, never()).save(any());
    }

    /** A rejection is recorded against the customer id too: a borrower who edits their profile mobile
     *  after a manual reject must still be turned away. */
    @Test
    void rejectionBlockHoldsOnTheCustomerIdAfterTheBorrowerChangesTheirMobile() {
        actor("7", "BORROWER");
        ApplicationRejection block = new ApplicationRejection();
        block.setReasonCode(ApplicationRejection.MANUAL);
        block.setBlockedUntil(java.time.Instant.now().plusSeconds(86_400));
        when(rejectionRepository.findFirstByCustomerIdAndBlockedUntilAfterOrderByBlockedUntilDesc(
                eq(7L), any())).thenReturn(Optional.of(block));

        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NOT_ELIGIBLE");
    }

    @Test
    void creditToActiveHappyPath() {
        LoanApplication app = appAt(ApplicationStatus.KYC_PENDING);
        Loan loan = new Loan();
        loan.setId(99L);
        when(loanService.disburse(any(), any(), any())).thenReturn(loan);

        actor("head1", "CREDIT_HEAD");
        flow.assignExecutive(1L, 55L);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.CREDIT_EXEC_PENDING);

        // The executive's sanction is FINAL — no Head counter-approval (V45).
        actor("55", "CREDIT_EXECUTIVE");
        flow.sanction(1L, 2_000_000L, weekdayDay(28), "salary slips verified");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
        assertThat(app.getSanctionedAmountPaise()).isEqualTo(2_000_000L);
        assertThat(app.getSalaryCreditDay()).isEqualTo(weekdayDay(28));
        assertThat(app.getApprovedRepaymentDate()).isAfter(LocalDate.now());

        // The borrower accepts the offer, drawing down less than the ceiling. Phase 3's offer screens
        // sit in front of this call; all it needs from them is a signed sanction letter.
        actor("7", "BORROWER");
        esigned(1L);
        app.setAmountRequested(1_500_000L); // chosen on the offer screen, before signing
        flow.acceptOffer(1L, 1_500_000L);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.DISBURSEMENT_PENDING);
        assertThat(app.getAmountRequested()).isEqualTo(1_500_000L);

        // The Disbursement Head makes the transfer and releases it directly — no accountant hop
        // behind them since V47 (decision 42).
        actor("disb1", "DISBURSEMENT_HEAD");
        flow.disbursementDecision(1L, true, "UTR123", "UTR ok");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.ACTIVE);
        assertThat(app.getLoanId()).isEqualTo(99L);
    }

    @Test
    void acceptOfferRejectsMoreThanTheSanctionedCeiling() {
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        actor("7", "BORROWER");
        esigned(1L);
        app.setAmountRequested(2_500_000L);

        assertThatThrownBy(() -> flow.acceptOffer(1L, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("exceeds the sanctioned amount");
    }

    @Test
    void acceptOfferIgnoresACallerSuppliedAmountAndUsesTheSignedOne() {
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        app.setAmountRequested(1_500_000L);
        actor("7", "BORROWER");
        esigned(1L);

        flow.acceptOffer(1L, 1_000_000L);

        assertThat(app.getAmountRequested()).isEqualTo(1_500_000L);
    }

    @Test
    void overrideRequiresMandateOverridePermission() {
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        esigned(1L);
        lenient().when(mandateService.isBankUnsupported(1L)).thenReturn(true);

        for (String role : new String[] {"CREDIT_HEAD", "CREDIT_EXECUTIVE", "ACCOUNTANT", "TELECALLER", "DSA", "BORROWER"}) {
            actor("9", role);
            assertThatThrownBy(() -> flow.mandateOverride(1L, "bank cannot do api mandate"))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        }
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
    }

    @Test
    void overrideRoutesBankUnsupportedFileToDisbursement() {
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        esigned(1L);
        when(mandateService.isBankUnsupported(1L)).thenReturn(true);
        actor("disb1", "DISBURSEMENT_HEAD");

        flow.mandateOverride(1L, "co-operative bank, no API mandate");

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.DISBURSEMENT_PENDING);
        ArgumentCaptor<ApplicationEvent> ev = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventRepository).save(ev.capture());
        assertThat(ev.getValue().getAction()).isEqualTo("MANDATE_OVERRIDE");
        assertThat(ev.getValue().getActorId()).isEqualTo("disb1");
        assertThat(ev.getValue().getNotes()).contains("co-operative bank, no API mandate");
    }

    @Test
    void overrideIsRefusedWhenTheMandateIsAnythingButBankUnsupported() {
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        esigned(1L);
        when(mandateService.isBankUnsupported(1L)).thenReturn(false); // failed / pending / none: borrower retries
        actor("admin1", "ADMIN");

        assertThatThrownBy(() -> flow.mandateOverride(1L, "please"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "MANDATE_OVERRIDE_NOT_ALLOWED");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
    }

    @Test
    void overrideNeedsAReasonAndASignedAgreement() {
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        when(mandateService.isBankUnsupported(1L)).thenReturn(true);
        actor("admin1", "ADMIN");

        assertThatThrownBy(() -> flow.mandateOverride(1L, "reason"))
                .hasFieldOrPropertyWithValue("code", "AGREEMENT_NOT_SIGNED");
        esigned(1L);
        assertThatThrownBy(() -> flow.mandateOverride(1L, "  "))
                .hasFieldOrPropertyWithValue("code", "NOTE_REQUIRED");
    }

    @Test
    void acceptOfferRefusesWithoutAMandateWhenTheFlagIsOn() {
        actor("7", "BORROWER");
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        esigned(1L);
        when(mandateService.mandateRequired(app)).thenReturn(true);

        assertThatThrownBy(() -> flow.acceptOffer(1L, 2_000_000L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "MANDATE_REQUIRED");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
    }

    @Test
    void acceptOfferRefusesAnUnsignedSanctionLetter() {
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        actor("7", "BORROWER");

        assertThatThrownBy(() -> flow.acceptOffer(1L, 2_000_000L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Sign your sanction letter");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
    }

    /**
     * esignInit writes a PENDING row before the borrower has signed anything. That row used to satisfy
     * the gate, and six loans were disbursed on abandoned Signzy sessions (Sep 2026).
     */
    @Test
    void acceptOfferRefusesAStartedButUnsignedESign() {
        LoanApplication app = appAt(ApplicationStatus.SANCTIONED);
        app.setSanctionedAmountPaise(2_000_000L);
        actor("7", "BORROWER");
        com.navix.loan.entity.ApplicationVerification row = new com.navix.loan.entity.ApplicationVerification();
        row.setApplicationId(1L);
        row.setCheckType(ApplicationVerificationService.ESIGN);
        row.setStatus(ApplicationVerificationService.PENDING);
        when(verificationRepository.findByApplicationIdAndCheckType(1L, ApplicationVerificationService.ESIGN))
                .thenReturn(Optional.of(row));

        assertThatThrownBy(() -> flow.acceptOffer(1L, 2_000_000L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Sign your sanction letter");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
    }

    /** Stand in for the borrower having eSigned their Key Fact Statement (V46). */
    private void esigned(Long appId) {
        com.navix.loan.entity.ApplicationVerification row =
                new com.navix.loan.entity.ApplicationVerification();
        row.setApplicationId(appId);
        row.setCheckType(ApplicationVerificationService.ESIGN);
        row.setStatus(ApplicationVerificationService.PASS);
        lenient().when(verificationRepository.findByApplicationIdAndCheckType(
                appId, ApplicationVerificationService.ESIGN)).thenReturn(Optional.of(row));
    }

    @Test
    void sanctionIsBlockedWhileADuplicateAadhaarFlagIsUnresolved() {
        LoanApplication app = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        actor("head1", "CREDIT_HEAD");
        com.navix.loan.entity.ApplicationVerification flag = new com.navix.loan.entity.ApplicationVerification();
        flag.setCheckType("AADHAAR_DUPLICATE");
        flag.setStatus("REVIEW");
        when(verificationRepository.findByApplicationIdAndCheckType(1L, "AADHAAR_DUPLICATE"))
                .thenReturn(java.util.Optional.of(flag));

        assertThatThrownBy(() -> flow.sanction(1L, 2_000_000L, weekdayDay(20), null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "AADHAAR_DUPLICATE_UNRESOLVED");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.CREDIT_EXEC_PENDING);

        // A reviewer who confirmed it is the same person (manual override → PASS) unblocks it.
        flag.setStatus("PASS");
        flow.sanction(1L, 2_000_000L, weekdayDay(20), null);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
    }

    @Test
    void sanctionRejectsAnInvalidSalaryCreditDay() {
        LoanApplication app = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        app.setAssignedExecutiveId(55L);
        actor("55", "CREDIT_EXECUTIVE");

        assertThatThrownBy(() -> flow.sanction(1L, 2_000_000L, 32, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("between 1 and 31");
    }

    /** A salary day that projects a Sunday repayment date is refused; nothing is sanctioned. */
    @Test
    void sanctionRefusesASundayRepaymentDate() {
        LoanApplication app = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        app.setAssignedExecutiveId(55L);
        actor("55", "CREDIT_EXECUTIVE");

        assertThatThrownBy(() -> flow.sanction(1L, 2_000_000L, sundayDay(), null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "DUE_DATE_SUNDAY");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.CREDIT_EXEC_PENDING);
        assertThat(app.getApprovedRepaymentDate()).isNull();
    }

    /** A clean reborrow whose carried salary day projects a Sunday goes to credit review, not auto-sanction. */
    @Test
    void reborrowWithASundayRepaymentDateGoesToCreditReview() {
        actor("7", "BORROWER");
        LoanApplication prior = priorApp();
        prior.setSalaryCreditDay(sundayDay());
        prior.setSanctionedAmountPaise(1_250_000L);
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(15));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of());

        LoanApplication out = flow.reborrow();

        assertThat(out.getStatus()).isEqualTo(ApplicationStatus.KYC_PENDING);
        assertThat(out.getApprovedRepaymentDate()).isNull();
    }

    @Test
    void rejectLeadRecordsAManualRegisterRowWithA30DayBlock() {
        LoanApplication app = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        app.setAssignedExecutiveId(55L);
        actor("55", "CREDIT_EXECUTIVE");

        flow.rejectLead(1L, "salary slips inconsistent");

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        ArgumentCaptor<ApplicationRejection> captor = ArgumentCaptor.forClass(ApplicationRejection.class);
        verify(rejectionRepository).save(captor.capture());
        assertThat(captor.getValue().getReasonCode()).isEqualTo(ApplicationRejection.MANUAL);
        assertThat(captor.getValue().getAuto()).isFalse();
        // A reject means the door is shut for a month. Fixable paperwork should be parked, not rejected.
        assertThat(captor.getValue().getBlockedUntil())
                .isCloseTo(Instant.now().plus(Duration.ofDays(ApplicationFlowService.MANUAL_REJECT_BLOCK_DAYS)),
                        within(1, java.time.temporal.ChronoUnit.MINUTES));
    }

    /**
     * The hole this block closes: a borrower rejected by credit used to tap "Borrow again" moments
     * later and come back PRE_APPROVED, skipping both KYC and credit review.
     */
    @Test
    void reborrowIsBlockedByTheCoolingOffFromAManualReject() {
        actor("7", "BORROWER");
        LoanApplication rejected = priorApp();
        rejected.setStatus(ApplicationStatus.REJECTED);
        CustomerProfile profile = priorProfile();
        profile.setMobile("9000000000"); // the block is keyed on the mobile, not the customer id
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(rejected));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(profile));
        ApplicationRejection block = new ApplicationRejection();
        block.setBlockedUntil(Instant.now().plus(Duration.ofDays(29)));
        when(rejectionRepository.findFirstByMobileAndBlockedUntilAfterOrderByBlockedUntilDesc(
                eq("9000000000"), any())).thenReturn(Optional.of(block));

        assertThatThrownBy(() -> flow.reborrow())
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NOT_ELIGIBLE");
    }

    /**
     * Sep 2026, #10737: the cooling-off lapsed, the borrower tapped "Borrow again", and with no loans
     * at all isDisqualifiedByHistory found nothing bad — so a lead rejected for a fake salary slip came
     * back PRE_APPROVED. A rejected prior application is not something to borrow against.
     */
    @Test
    void reborrowWithoutAnyRepaidLoanIsNoPriorLoan() {
        actor("7", "BORROWER");
        LoanApplication rejected = priorApp();
        rejected.setStatus(ApplicationStatus.REJECTED);
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(rejected));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of()); // never borrowed

        assertThatThrownBy(() -> flow.reborrow())
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NO_PRIOR_LOAN");
        verify(applicationRepository, never()).save(any());
    }

    /** A pre-approval minted by the old gap (no repaid loan) must not fast-track to disbursement. */
    @Test
    void applyOnPreApprovedWithoutRepaidLoanIsNotEligible() {
        LoanApplication app = appAt(ApplicationStatus.PRE_APPROVED);
        actor("7", "BORROWER");
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of());

        assertThatThrownBy(() -> flow.apply(1L, 1_000_000L, "medical", 1_500_000L, 30))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NOT_ELIGIBLE");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.PRE_APPROVED);
    }

    @Test
    void adminCanRejectAPreApprovedLead() {
        LoanApplication app = appAt(ApplicationStatus.PRE_APPROVED);
        actor("1", "ADMIN");

        flow.rejectLead(1L, "Pre-approved without a repaid loan");

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        verify(rejectionRepository).save(any(ApplicationRejection.class));
    }

    @Test
    void creditHeadCannotRejectAPreApprovedLead() {
        LoanApplication app = appAt(ApplicationStatus.PRE_APPROVED);
        actor("2", "CREDIT_HEAD");

        assertThatThrownBy(() -> flow.rejectLead(1L, "no"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.PRE_APPROVED);
    }

    @Test
    void markPendingTagsWithoutChangingStatus() {
        LoanApplication app = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        app.setAssignedExecutiveId(55L);
        actor("55", "CREDIT_EXECUTIVE");

        flow.markPending(1L, "waiting on bank statement");

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.CREDIT_EXEC_PENDING);
        assertThat(app.getPendingReason()).isEqualTo("waiting on bank statement");
        assertThat(app.getMarkedPendingAt()).isNotNull();
    }

    @Test
    void disbursementWithTxnRefSkipsAccountantAndActivates() {
        LoanApplication app = appAt(ApplicationStatus.DISBURSEMENT_PENDING);
        Loan loan = new Loan();
        loan.setId(99L);
        when(loanService.disburse(any(), any(), any())).thenReturn(loan);

        actor("disb1", "DISBURSEMENT_HEAD");
        flow.disbursementDecision(1L, true, "UTR999", "released");

        // Skips ACCOUNTANT_PENDING entirely: DISBURSEMENT_PENDING → DISBURSED → ACTIVE.
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.ACTIVE);
        assertThat(app.getLoanId()).isEqualTo(99L);
    }

    /** A disbursement reject with no reason gives staff no record of why — refused, same as {@code
     *  rejectLead} and {@code adminForceDisbursementPending}. */
    @Test
    void disbursementRejectWithABlankNoteThrowsNoteRequired() {
        appAt(ApplicationStatus.DISBURSEMENT_PENDING);
        actor("disb1", "DISBURSEMENT_HEAD");

        assertThatThrownBy(() -> flow.disbursementDecision(1L, false, null, "   "))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "NOTE_REQUIRED");
    }

    /** A non-blank disbursement reject closes the old asymmetry: it now writes a MANUAL register row
     *  with the same 30-day cooling-off block as a credit {@code rejectLead}. */
    @Test
    void disbursementRejectWithAReasonRecordsAManualRegisterRowWithA30DayBlock() {
        LoanApplication app = appAt(ApplicationStatus.DISBURSEMENT_PENDING);
        actor("disb1", "DISBURSEMENT_HEAD");

        flow.disbursementDecision(1L, false, null, "bank rejected the beneficiary details");

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        ArgumentCaptor<ApplicationRejection> captor = ArgumentCaptor.forClass(ApplicationRejection.class);
        verify(rejectionRepository).save(captor.capture());
        assertThat(captor.getValue().getReasonCode()).isEqualTo(ApplicationRejection.MANUAL);
        assertThat(captor.getValue().getAuto()).isFalse();
        assertThat(captor.getValue().getBlockedUntil())
                .isCloseTo(Instant.now().plus(Duration.ofDays(ApplicationFlowService.MANUAL_REJECT_BLOCK_DAYS)),
                        within(1, java.time.temporal.ChronoUnit.MINUTES));
    }

    /**
     * The transaction id is the evidence that the transfer happened. Accepting without one used to
     * park the file with an accountant; with that hop gone (V47) it would release money on nothing
     * but an assertion, so it is refused.
     */
    @Test
    void disbursementWithoutTxnRefIsRefused() {
        LoanApplication app = appAt(ApplicationStatus.DISBURSEMENT_PENDING);
        actor("disb1", "DISBURSEMENT_HEAD");

        assertThatThrownBy(() -> flow.disbursementDecision(1L, true, "   ", null)) // blank counts as none
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("transaction id");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.DISBURSEMENT_PENDING);
    }

    /** A failed transfer goes back to the Disbursement Head, who owns the release. */
    @Test
    void retryReturnsAFailedTransferToTheDisbursementHead() {
        LoanApplication app = appAt(ApplicationStatus.DISBURSEMENT_FAILED);
        actor("disb1", "DISBURSEMENT_HEAD");
        flow.retryDisbursement(1L);

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.DISBURSEMENT_PENDING);
    }

    @Test
    void assignRejectsNonActiveOrNonExecutiveAssignee() {
        appAt(ApplicationStatus.KYC_PENDING);
        when(staffDirectory.isActiveWithRole(55L, "CREDIT_EXECUTIVE")).thenReturn(false);
        actor("head1", "CREDIT_HEAD");
        assertThatThrownBy(() -> flow.assignExecutive(1L, 55L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("active Credit Executive");
    }

    @Test
    void creditHeadCanAssignTheFileToThemselves() {
        LoanApplication app = appAt(ApplicationStatus.KYC_PENDING);
        actor("12", "CREDIT_HEAD");

        flow.assignExecutive(1L, 12L);

        assertThat(app.getAssignedExecutiveId()).isEqualTo(12L);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.CREDIT_EXEC_PENDING);
    }

    @Test
    void creditHeadCanReassignWithoutClearingPendingNotes() {
        LoanApplication app = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        app.setAssignedExecutiveId(55L);
        app.setPendingReason("waiting on bank statement");
        app.setMarkedPendingAt(Instant.now());
        actor("12", "CREDIT_HEAD");

        flow.assignExecutive(1L, 56L);

        assertThat(app.getAssignedExecutiveId()).isEqualTo(56L);
        assertThat(app.getPendingReason()).isEqualTo("waiting on bank statement");
        assertThat(events).anySatisfy(e -> {
            assertThat(e.getAction()).isEqualTo("REASSIGN");
            assertThat(e.getNotes()).contains("previousExecutiveId=55", "newExecutiveId=56");
        });
    }

    @Test
    void creditExecutiveOnlySeesAndActsOnAssignedFiles() {
        LoanApplication mine = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        mine.setAssignedExecutiveId(55L);
        LoanApplication somebodyElses = new LoanApplication();
        somebodyElses.setId(2L);
        somebodyElses.setStatus(ApplicationStatus.CREDIT_EXEC_PENDING);
        somebodyElses.setAssignedExecutiveId(56L);
        when(applicationRepository.findById(2L)).thenReturn(Optional.of(somebodyElses));
        // byStatus is spec-based (V53's date filter), so the executive-scoping filter is applied
        // inside the Specification rather than via a named finder — stub the generic findAll.
        when(applicationRepository.findAll(
                any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Sort.class)))
                .thenReturn(List.of(mine));
        actor("55", "CREDIT_EXECUTIVE");

        assertThat(flow.byStatus(ApplicationStatus.CREDIT_EXEC_PENDING)).containsExactly(mine);
        assertThatThrownBy(() -> flow.markPending(2L, "not mine"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("assigned");
    }

    @Test
    void logEventPersistsTheActingRoleWhenSetAndNullWhenNot() {
        appAt(ApplicationStatus.KYC_PENDING);
        ActorContext.set(new CurrentActor("1", "Root", "ADMIN", "CREDIT_HEAD"));
        flow.assignExecutive(1L, 55L);
        assertThat(events.get(events.size() - 1).getActingRole()).isEqualTo("CREDIT_HEAD");
        assertThat(events.get(events.size() - 1).getActorRole()).isEqualTo("ADMIN");

        actor("12", "CREDIT_HEAD");
        flow.assignExecutive(1L, 56L);
        assertThat(events.get(events.size() - 1).getActingRole()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void byStatusNarrowsToTheExecutiveWhenAnAdminWorksAsOne() {
        when(applicationRepository.findAll(
                any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Sort.class)))
                .thenReturn(List.of());
        // Unidentifiable staff id: narrowing fails closed (no query at all) only if the executive
        // branch was taken, so this proves the decision follows the acting role.
        ActorContext.set(new CurrentActor("root", "Root", "ADMIN", "CREDIT_EXECUTIVE"));
        assertThat(flow.byStatus(ApplicationStatus.CREDIT_EXEC_PENDING)).isEmpty();
        verify(applicationRepository, never()).findAll(
                any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Sort.class));

        ActorContext.set(new CurrentActor("root", "Root", "ADMIN"));
        flow.byStatus(ApplicationStatus.CREDIT_EXEC_PENDING);
        verify(applicationRepository).findAll(
                any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Sort.class));
    }

    @Test
    void createDraft_isTheBorrowersOwn_orAnAdminsOverride() {
        actor("7", "BORROWER");
        assertThatThrownBy(() -> flow.createDraft(8L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");

        for (String role : new String[] {"DSA", "TELECALLER", "CREDIT_EXECUTIVE"}) {
            actor("41", role);
            assertThatThrownBy(() -> flow.createDraft(8L))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        }
        verify(applicationRepository, never()).save(any());

        actor("1", "ADMIN");
        assertThat(flow.createDraft(8L).getCustomerId()).isEqualTo(8L);
    }

    /** A repaid-loan customer coming through signup must not get a blank draft over their profile. */
    @Test
    void createDraft_sendsARepaidLoanCustomerToReborrow() {
        actor("7", "BORROWER");
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp())); // CLOSED
        when(loanRepository.findByCustomerId(7L))
                .thenReturn(List.of(loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5))));

        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "RETURNING_BORROWER");
        verify(applicationRepository, never()).save(any());
    }

    /** Waitlist mode (V76): no new DRAFT while onboarding is paused; reborrow is untouched. */
    @Test
    void createDraft_refusesWhileOnboardingIsPaused_butReborrowStillWorks() {
        when(featureFlags.isEnabled(OnboardingWaitlistService.FLAG, false)).thenReturn(true);
        actor("7", "BORROWER");

        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "ONBOARDING_PAUSED");
        verify(applicationRepository, never()).save(any());

        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        when(loanRepository.findByCustomerId(7L))
                .thenReturn(List.of(loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5))));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of());
        assertThat(flow.reborrow().getStatus()).isEqualTo(ApplicationStatus.PRE_APPROVED);
    }

    /** Close switch: no new DRAFT and no reborrow while applications are closed. */
    @Test
    void createDraftAndReborrow_refuseWhileApplicationsAreClosed() {
        when(featureFlags.isEnabled(IntakeSwitchService.FLAG, false)).thenReturn(true);
        actor("7", "BORROWER");

        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "APPLICATIONS_CLOSED");
        assertThatThrownBy(() -> flow.reborrow())
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "APPLICATIONS_CLOSED");
        verify(applicationRepository, never()).save(any());
    }

    /** Close switch is the last check: a borrower with a file in flight is still routed to it. */
    @Test
    void closedSwitch_doesNotMaskActiveApplication() {
        lenient().when(featureFlags.isEnabled(IntakeSwitchService.FLAG, false)).thenReturn(true);
        actor("7", "BORROWER");
        LoanApplication pending = new LoanApplication();
        pending.setId(10L);
        pending.setCustomerId(7L);
        pending.setStatus(ApplicationStatus.KYC_PENDING);
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(pending));

        assertThatThrownBy(() -> flow.createDraft(7L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "ACTIVE_APPLICATION");
        assertThatThrownBy(() -> flow.reborrow())
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "ACTIVE_APPLICATION");
    }

    @Test
    void createDraft_stampsCreatedAt() {
        actor("7", "BORROWER");
        LoanApplication saved = flow.createDraft(7L);
        assertThat(saved.getCreatedAt()).isNotNull().isBeforeOrEqualTo(Instant.now());
    }

    @Test
    void byStatus_sortsNewestFirst() {
        actor("1", "ADMIN");
        ArgumentCaptor<org.springframework.data.domain.Sort> sortCaptor =
                ArgumentCaptor.forClass(org.springframework.data.domain.Sort.class);
        when(applicationRepository.findAll(
                any(org.springframework.data.jpa.domain.Specification.class), sortCaptor.capture()))
                .thenReturn(List.of());

        flow.byStatus(ApplicationStatus.KYC_PENDING);

        org.springframework.data.domain.Sort.Order order = sortCaptor.getValue().iterator().next();
        assertThat(order.getProperty()).isEqualTo("createdAt");
        assertThat(order.getDirection()).isEqualTo(org.springframework.data.domain.Sort.Direction.DESC);
    }

    @Test
    void illegalTransitionIsRejected() {
        LoanApplication app = appAt(ApplicationStatus.DRAFT);
        app.setAssignedExecutiveId(55L);
        actor("55", "CREDIT_EXECUTIVE");
        assertThatThrownBy(() -> flow.sanction(1L, 2_000_000L, weekdayDay(20), null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("not allowed");
    }

    @Test
    void wrongRoleIsForbidden() {
        appAt(ApplicationStatus.DRAFT);
        actor("head1", "CREDIT_HEAD"); // submitKyc requires BORROWER
        assertThatThrownBy(() -> flow.submitKyc(1L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("requires role BORROWER");
    }

    @Test
    void kycApprovalAdvancesFromPending() {
        LoanApplication app = appAt(ApplicationStatus.KYC_PENDING);
        actor("exec1", "CREDIT_EXECUTIVE"); // the credit team absorbed KYC approval (V45)
        flow.decideKyc(1L, true, "verified");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.KYC_APPROVED);
    }

    @Test
    void closeForLoanClosesActiveApplication() {
        LoanApplication app = appAt(ApplicationStatus.ACTIVE);
        when(applicationRepository.findByLoanId(99L)).thenReturn(Optional.of(app));
        actor("acct1", "ACCOUNTANT");

        flow.closeForLoan(99L);

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.CLOSED);
        assertThat(events).last().satisfies(e -> {
            assertThat(e.getAction()).isEqualTo("REPAID");
            assertThat(e.getNotes()).isEqualTo("Loan fully repaid");
        });
    }

    @Test
    void closeForLoanBySettlementLogsSettledNotRepaid() {
        LoanApplication app = appAt(ApplicationStatus.OVERDUE);
        when(applicationRepository.findByLoanId(99L)).thenReturn(Optional.of(app));
        actor("ch1", "COLLECTION_HEAD");

        flow.closeForLoanBySettlement(99L, "Closed by approved settlement of ₹7,000.00 (full & final)");

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.CLOSED);
        assertThat(events).last().satisfies(e -> {
            assertThat(e.getAction()).isEqualTo("SETTLED");
            assertThat(e.getToStatus()).isEqualTo(ApplicationStatus.CLOSED);
            assertThat(e.getNotes()).isEqualTo("Closed by approved settlement of ₹7,000.00 (full & final)");
        });
    }

    @Test
    void closeForLoanIgnoresNonActiveApplication() {
        LoanApplication app = appAt(ApplicationStatus.DISBURSEMENT_PENDING);
        when(applicationRepository.findByLoanId(99L)).thenReturn(Optional.of(app));

        flow.closeForLoan(99L);

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.DISBURSEMENT_PENDING);
    }

    @Test
    void closeForLoanNoOpWhenNoApplicationForLoan() {
        when(applicationRepository.findByLoanId(77L)).thenReturn(Optional.empty());
        flow.closeForLoan(77L); // must not throw
    }

    // ---- returning-borrower reborrow + review gate ---------------------------------

    /** A returning borrower in good standing (no past delinquency) is pre-approved. */
    /** V114: an old case without the Aadhaar number / structured address completes its profile first. */
    @Test
    void reborrowIsRefusedWithProfileIncompleteUntilTheProfileIsComplete() {
        actor("7", "BORROWER");
        LoanApplication prior = priorApp();
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(15))));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of());
        when(profileCompletion.status(7L)).thenReturn(new ProfileCompletionService.Status(true, false, null));

        assertThatThrownBy(() -> flow.reborrow())
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "PROFILE_INCOMPLETE");
        verify(applicationRepository, never()).save(any());
    }

    @Test
    void reborrowCleanHistoryIsPreApproved() {
        actor("7", "BORROWER");
        LoanApplication prior = priorApp(); // CLOSED, salary day 30
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of()); // paid on time

        LoanApplication result = flow.reborrow();

        assertThat(result.getStatus()).isEqualTo(ApplicationStatus.PRE_APPROVED);
        // 25%-of-salary model: priorProfile() salary is 6_000_000 paise (₹60,000).
        // 6_000_000 * 0.25 = 1_500_000, already a ₹100 (10_000-paise) multiple, well under the
        // ₹10,00,000 (100_000_000-paise) instant cap -> eligible limit = 1_500_000.
        assertThat(result.getEligibleLimit()).isEqualTo(1_500_000L);
        assertThat(result.getSalaryCreditDay()).isEqualTo(weekdayDay(30));
    }

    /**
     * A reborrow clones the prior profile's credit-brief facts, so it must clone the CREDIT_BRIEF
     * document with them — pointing at the same S3 object, no re-render. Leaving the document behind
     * put every reborrow in the facts-without-PDF state that makes CreditBriefService try to
     * regenerate on read, which 500s any read-only caller.
     */
    /**
     * Inbox control does not become untrue between advances, and JourneyService.derive now reads both
     * flags to decide whether screen 6 is finished. Without the carry-forward every returning
     * borrower is sent back to /signup/email to re-prove addresses they already proved.
     */
    @Test
    void reborrowCarriesBothEmailVerificationFlagsOntoTheNewProfile() {
        actor("7", "BORROWER");
        LoanApplication prior = priorApp();
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        CustomerProfile priorProfile = priorProfile();
        priorProfile.setEmail("borrower@example.com");
        priorProfile.setOfficialEmail("borrower@acme.com");
        priorProfile.setPersonalEmailVerified(true);
        priorProfile.setOfficialEmailOtpVerified(true);
        priorProfile.setCommHouseNo("12B");
        priorProfile.setCommPincode("122001");
        priorProfile.setAadhaar("234567890124"); // never carried: the offer journey asks for it again
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of());

        flow.reborrow();

        ArgumentCaptor<CustomerProfile> captor = ArgumentCaptor.forClass(CustomerProfile.class);
        verify(profileRepository).save(captor.capture());
        CustomerProfile copy = captor.getValue();
        assertThat(copy.getPersonalEmailVerified()).isTrue();
        assertThat(copy.getOfficialEmailOtpVerified()).isTrue();
        assertThat(copy.getOfficialEmail()).isEqualTo("borrower@acme.com");
        assertThat(copy.getCommHouseNo()).isEqualTo("12B");
        assertThat(copy.getCommPincode()).isEqualTo("122001");
        assertThat(copy.getAadhaar()).isNull();
    }

    @Test
    void reborrowCarriesTheCreditBriefDocumentOntoTheNewApplication() {
        actor("7", "BORROWER");
        LoanApplication prior = priorApp();
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of());
        ApplicationDocument brief = new ApplicationDocument();
        brief.setApplicationId(10L);
        brief.setDocType(CreditBriefService.DOC_TYPE);
        brief.setFileName("credit-brief.pdf");
        brief.setContentType("application/pdf");
        brief.setSizeBytes(4096L);
        brief.setS3ObjectKey("applications/10/credit_brief/credit-brief.pdf");
        when(documentRepository.findFirstByApplicationIdAndDocTypeOrderByIdDesc(
                10L, CreditBriefService.DOC_TYPE)).thenReturn(Optional.of(brief));
        // The new draft has no brief of its own yet (the copy is idempotent on that check).
        when(documentRepository.findFirstByApplicationIdAndDocTypeOrderByIdDesc(
                99L, CreditBriefService.DOC_TYPE)).thenReturn(Optional.empty());
        // The real repository assigns the identity on insert; the shared stub echoes the argument back.
        when(applicationRepository.save(any())).thenAnswer(i -> {
            LoanApplication saved = i.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(99L);
            }
            return saved;
        });

        flow.reborrow();

        ArgumentCaptor<ApplicationDocument> captor = ArgumentCaptor.forClass(ApplicationDocument.class);
        verify(documentRepository).save(captor.capture());
        ApplicationDocument copy = captor.getValue();
        assertThat(copy.getDocType()).isEqualTo(CreditBriefService.DOC_TYPE);
        // Same object in S3 — the copy is a pointer, not a re-render.
        assertThat(copy.getS3ObjectKey()).isEqualTo(brief.getS3ObjectKey());
        assertThat(copy.getSizeBytes()).isEqualTo(4096L);
        assertThat(copy.getData()).isNull();
    }

    /**
     * The Phase-4 engine rule (V47, decision 47): being a few days late is not disqualifying — the
     * product already prices those days as a penalty. Exactly at the five-day tolerance still passes.
     */
    @Test
    void reborrowForgivesARepaymentWithinTheLateTolerance() {
        actor("7", "BORROWER");
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(20));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of(
                paidOn(50L, closed.getDueDate().plusDays(ApplicationFlowService.LATE_REPAYMENT_TOLERANCE_DAYS))));

        assertThat(flow.reborrow().getStatus()).isEqualTo(ApplicationStatus.PRE_APPROVED);
    }

    /** One day past the tolerance, and the borrower is auto-rejected — there is no review queue. */
    @Test
    void reborrowRejectsARepaymentBeyondTheLateTolerance() {
        actor("7", "BORROWER");
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(20));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of(
                paidOn(50L, closed.getDueDate().plusDays(ApplicationFlowService.LATE_REPAYMENT_TOLERANCE_DAYS + 1))));

        assertThat(flow.reborrow().getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        ArgumentCaptor<ApplicationRejection> captor = ArgumentCaptor.forClass(ApplicationRejection.class);
        verify(rejectionRepository).save(captor.capture());
        assertThat(captor.getValue().getReasonCode()).isEqualTo(ApplicationRejection.PAST_DELINQUENCY);
    }

    /** BRE past-delinquency rule switched off: a late history is ignored and the clean path runs. */
    @Test
    void reborrowPastDelinquencyRuleOffTakesTheCleanPath() {
        when(bre.isOn(com.navix.loan.bre.BreRuleCatalog.PAST_DELINQUENCY_REJECT)).thenReturn(false);
        actor("7", "BORROWER");
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(20));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        lenient().when(paymentRepository.findByLoanId(50L)).thenReturn(List.of(
                paidOn(50L, closed.getDueDate().plusDays(ApplicationFlowService.LATE_REPAYMENT_TOLERANCE_DAYS + 1))));

        assertThat(flow.reborrow().getStatus()).isEqualTo(ApplicationStatus.PRE_APPROVED);
        verify(rejectionRepository, never()).save(any());
    }

    /** With the rule off, a customer who never repaid still has no repaid advance to borrow against. */
    @Test
    void reborrowPastDelinquencyRuleOffStillNeedsARepaidLoan() {
        when(bre.isOn(com.navix.loan.bre.BreRuleCatalog.PAST_DELINQUENCY_REJECT)).thenReturn(false);
        actor("7", "BORROWER");
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(
                loanAt(50L, LoanStatus.IN_COLLECTIONS, LocalDate.now().minusDays(3))));

        assertThatThrownBy(() -> flow.reborrow())
                .hasFieldOrPropertyWithValue("code", "NO_PRIOR_LOAN");
    }

    /** BRE auto-sanction off: a clean returning borrower goes to the credit queue, not SANCTIONED. */
    @Test
    void reborrowAutoSanctionOffGoesToCreditReview() {
        when(bre.isOn(com.navix.loan.bre.BreRuleCatalog.REBORROW_AUTO_SANCTION)).thenReturn(false);
        actor("7", "BORROWER");
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of());

        assertThat(flow.reborrow().getStatus()).isEqualTo(ApplicationStatus.KYC_PENDING);
        ArgumentCaptor<ApplicationEvent> ev = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventRepository, org.mockito.Mockito.atLeastOnce()).save(ev.capture());
        assertThat(ev.getAllValues()).extracting(ApplicationEvent::getAction).contains("REBORROW_CREDIT_REVIEW");
    }

    @Test
    void sanctionDuplicateBlockRuleOffLetsTheSanctionThrough() {
        when(bre.isOn(com.navix.loan.bre.BreRuleCatalog.AADHAAR_DUPLICATE_SANCTION_BLOCK)).thenReturn(false);
        LoanApplication app = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        actor("head1", "CREDIT_HEAD");
        com.navix.loan.entity.ApplicationVerification flag = new com.navix.loan.entity.ApplicationVerification();
        flag.setCheckType("AADHAAR_DUPLICATE");
        flag.setStatus("REVIEW");
        lenient().when(verificationRepository.findByApplicationIdAndCheckType(1L, "AADHAAR_DUPLICATE"))
                .thenReturn(java.util.Optional.of(flag));

        flow.sanction(1L, 2_000_000L, weekdayDay(20), null);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
    }

    /** Never fully repaid — still owed past the due date — is disqualifying regardless of days. */
    @Test
    void reborrowRejectsALoanThatWasNeverFullyRepaid() {
        actor("7", "BORROWER");
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(
                loanAt(50L, LoanStatus.IN_COLLECTIONS, LocalDate.now().minusDays(3))));

        assertThat(flow.reborrow().getStatus()).isEqualTo(ApplicationStatus.REJECTED);
    }

    /** Late beyond tolerance, with NO allowance: still auto-rejected and never pinned a discount. */
    @Test
    void reborrowDisqualifiedWithoutAllowanceIsRejectedAndNotPinned() {
        actor("7", "BORROWER");
        Loan closed = lateClosedLoanSetup();
        com.navix.loan.entity.RepaymentDiscountOffer offer = unlockedOffer(closed);
        lenient().when(offerRepository.findByCustomerIdAndUsedApplicationIdIsNull(7L)).thenReturn(List.of(offer));

        LoanApplication out = flow.reborrow();

        assertThat(out.getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        assertThat(out.getFeeDiscountOfferId()).isNull();
        assertThat(out.getFeeDiscountPercent()).isNull();
    }

    /** With an allowance the file goes to the credit queue: KYC_PENDING, allowance consumed, never PRE_APPROVED. */
    @Test
    void reborrowDisqualifiedWithAllowanceGoesToCreditReviewAndConsumesIt() {
        actor("7", "BORROWER");
        lateClosedLoanSetup();
        com.navix.loan.entity.ReapplyAllowance allowance = new com.navix.loan.entity.ReapplyAllowance();
        allowance.setId(3L);
        when(allowanceRepository.findFirstByCustomerIdAndUsedApplicationIdIsNullOrderByIdAsc(7L))
                .thenReturn(Optional.of(allowance));
        when(allowanceRepository.consume(eq(3L), any(), any())).thenReturn(1);

        LoanApplication out = flow.reborrow();

        assertThat(out.getStatus()).isEqualTo(ApplicationStatus.KYC_PENDING);
        assertThat(out.getSanctionedAmountPaise()).isNull();
        assertThat(events).anyMatch(e -> "REBORROW_ALLOWED".equals(e.getAction()));
        verify(allowanceRepository).consume(eq(3L), any(), any());
    }

    /** A lost race on the allowance (consume matches no row) falls back to the auto-reject. */
    @Test
    void reborrowAllowanceAlreadyConsumedIsRejected() {
        actor("7", "BORROWER");
        lateClosedLoanSetup();
        com.navix.loan.entity.ReapplyAllowance allowance = new com.navix.loan.entity.ReapplyAllowance();
        allowance.setId(3L);
        when(allowanceRepository.findFirstByCustomerIdAndUsedApplicationIdIsNullOrderByIdAsc(7L))
                .thenReturn(Optional.of(allowance));
        when(allowanceRepository.consume(eq(3L), any(), any())).thenReturn(0);

        assertThat(flow.reborrow().getStatus()).isEqualTo(ApplicationStatus.REJECTED);
    }

    /** Clean history: the best unlocked offer is pinned (highest percent wins). */
    @Test
    void reborrowCleanHistoryPinsTheBestUnlockedOffer() {
        actor("7", "BORROWER");
        LoanApplication prior = priorApp();
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(loanRepository.findById(50L)).thenReturn(Optional.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of(paidOn(50L, closed.getDueDate())));
        com.navix.loan.entity.RepaymentDiscountOffer low = unlockedOffer(closed);
        low.setId(1L);
        low.setPercent((short) 3);
        com.navix.loan.entity.RepaymentDiscountOffer high = unlockedOffer(closed);
        high.setId(2L);
        high.setPercent((short) 6);
        when(offerRepository.findByCustomerIdAndUsedApplicationIdIsNull(7L)).thenReturn(List.of(low, high));

        LoanApplication out = flow.reborrow();

        assertThat(out.getFeeDiscountPercent()).isEqualTo((short) 6);
        assertThat(out.getFeeDiscountOfferId()).isEqualTo(2L);
    }

    private Loan lateClosedLoanSetup() {
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(20));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        lenient().when(loanRepository.findById(50L)).thenReturn(Optional.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of(
                paidOn(50L, closed.getDueDate().plusDays(ApplicationFlowService.LATE_REPAYMENT_TOLERANCE_DAYS + 1))));
        return closed;
    }

    private static com.navix.loan.entity.RepaymentDiscountOffer unlockedOffer(Loan loan) {
        com.navix.loan.entity.RepaymentDiscountOffer o = new com.navix.loan.entity.RepaymentDiscountOffer();
        o.setId(1L);
        o.setCustomerId(7L);
        o.setLoanId(loan.getId());
        o.setPercent((short) 5);
        o.setRepayBy(loan.getDueDate().plusDays(30));
        return o;
    }

    private static Payment paidOn(Long loanId, LocalDate on) {
        Payment p = new Payment();
        p.setLoanId(loanId);
        p.setStatus(PaymentStatus.VERIFIED);
        p.setPaidOn(on);
        return p;
    }

    /** Credit score does NOT gate reborrow: a clean-history borrower with a low rating is still pre-approved. */
    @Test
    void reborrowCleanHistoryLowStarStillPreApproved() {
        actor("7", "BORROWER");
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(priorApp()));
        CustomerProfile lowStar = priorProfile();
        lowStar.setCreditStarRating(new BigDecimal("3.5")); // below the old 4.0★ threshold — no longer gates
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(lowStar));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of()); // paid on time

        assertThat(flow.reborrow().getStatus()).isEqualTo(ApplicationStatus.PRE_APPROVED);
    }

    /** A pre-loan application still in the pipeline (e.g. awaiting KYC) blocks a fresh reborrow. */
    @Test
    void reborrowBlockedWhileApplicationInPipeline() {
        actor("7", "BORROWER");
        LoanApplication pending = new LoanApplication();
        pending.setId(10L);
        pending.setCustomerId(7L);
        pending.setStatus(ApplicationStatus.KYC_PENDING); // not yet a loan
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(pending));

        assertThatThrownBy(() -> flow.reborrow())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("in-progress application");
    }

    /**
     * One advance at a time: a borrower holding a live (ACTIVE) loan is now <b>blocked</b> from a fresh
     * reborrow — they must fully repay first (ACTIVE_LOAN). Checked before any profile lookup.
     */
    @Test
    void reborrowBlockedWhileLoanActive() {
        actor("7", "BORROWER");
        LoanApplication activeApp = new LoanApplication();
        activeApp.setId(10L);
        activeApp.setCustomerId(7L);
        activeApp.setStatus(ApplicationStatus.ACTIVE); // a live loan blocks a fresh reborrow
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(activeApp));

        assertThatThrownBy(() -> flow.reborrow())
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("ACTIVE_LOAN");
    }

    @Test
    void reborrowWithoutPriorProfileFails() {
        actor("7", "BORROWER");
        LoanApplication prior = new LoanApplication();
        prior.setId(10L);
        prior.setCustomerId(7L);
        prior.setStatus(ApplicationStatus.CANCELLED); // terminal, but no profile
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> flow.reborrow())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("No previous application");
    }

    @Test
    void sanctionRequiresACreditRole() {
        LoanApplication app = appAt(ApplicationStatus.CREDIT_EXEC_PENDING);
        app.setAssignedExecutiveId(55L);
        actor("acct1", "ACCOUNTANT");
        assertThatThrownBy(() -> flow.sanction(1L, 2_000_000L, weekdayDay(20), null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("CREDIT_EXECUTIVE or CREDIT_HEAD");
    }

    /** Pre-approved borrower applying skips the credit gates → straight to disbursement (fast-track). */
    @Test
    void applyFromPreApprovedRoutesStraightToDisbursement() {
        LoanApplication app = appAt(ApplicationStatus.PRE_APPROVED);
        // A genuine returning borrower: one fully repaid advance behind them.
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5))));
        actor("7", "BORROWER");
        flow.apply(1L, 1_000_000L, "medical", 1_500_000L, 30);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.DISBURSEMENT_PENDING);
        assertThat(app.getAssignedExecutiveId()).isNull(); // the fast-track discriminator
    }

    /** F11: the fast-track never passes acceptOffer, so it carries the same mandate gate. */
    @Test
    void applyFromPreApprovedIsBlockedWithoutAMandateWhenTheFlagIsOn() {
        LoanApplication app = appAt(ApplicationStatus.PRE_APPROVED);
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5))));
        when(mandateService.mandateRequired(app)).thenReturn(true);
        actor("7", "BORROWER");

        assertThatThrownBy(() -> flow.apply(1L, 1_000_000L, "medical", 1_500_000L, 30))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "MANDATE_REQUIRED");
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.PRE_APPROVED);
    }

    /** Reborrow reuse: applying without a salary day keeps the one carried onto the application. */
    @Test
    void applyWithoutSalaryDayKeepsCarriedDay() {
        LoanApplication app = appAt(ApplicationStatus.PRE_APPROVED);
        // A genuine returning borrower: one fully repaid advance behind them.
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(5))));
        app.setSalaryCreditDay(weekdayDay(15)); // carried over by reborrow() from the borrower's first loan
        actor("7", "BORROWER");
        flow.apply(1L, 1_000_000L, "medical", 1_500_000L, null);
        assertThat(app.getSalaryCreditDay()).isEqualTo(weekdayDay(15)); // not wiped by the null
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.DISBURSEMENT_PENDING);
    }

    // ---- audit trail actor-name enrichment + status counts ------------------------

    /** A BORROWER-role event resolves to the customer profile's full name. */
    @Test
    void eventViewsResolvesBorrowerNameFromProfile() {
        appAt(ApplicationStatus.KYC_PENDING); // customerId 7
        CustomerProfile p = new CustomerProfile();
        p.setApplicationId(1L);
        p.setFullName("Rakesh Kumar");
        when(profileRepository.findByApplicationId(1L)).thenReturn(Optional.of(p));
        events.add(event("7", "BORROWER"));

        List<EventView> views = flow.eventViews(1L);

        assertThat(views).hasSize(1);
        assertThat(views.get(0).actorName()).isEqualTo("Rakesh Kumar");
    }

    /** A staff-role event resolves to the staff directory's name. */
    @Test
    void eventViewsResolvesStaffNameFromDirectory() {
        appAt(ApplicationStatus.KYC_PENDING);
        when(staffDirectory.findStaff(42L))
                .thenReturn(Optional.of(new StaffSummary(42L, "Priya Sharma", "CREDIT_EXECUTIVE", true)));
        events.add(event("42", "CREDIT_EXECUTIVE"));

        List<EventView> views = flow.eventViews(1L);

        assertThat(views.get(0).actorName()).isEqualTo("Priya Sharma");
    }

    /** Unresolvable actors — unknown staff id or a non-numeric id — yield a null name, never a throw. */
    @Test
    void eventViewsReturnsNullNameWhenUnresolvable() {
        appAt(ApplicationStatus.KYC_PENDING);
        when(staffDirectory.findStaff(any())).thenReturn(Optional.empty());
        events.add(event("99", "CREDIT_HEAD"));          // unknown staff id → null
        events.add(event("not-a-number", "CREDIT_HEAD")); // non-numeric id → null, no throw

        List<EventView> views = flow.eventViews(1L);

        assertThat(views).hasSize(2);
        assertThat(views.get(0).actorName()).isNull();
        assertThat(views.get(1).actorName()).isNull();
    }

    /** No profile row for the app/customer → a borrower event's name is null (no throw). */
    @Test
    void eventViewsBorrowerNameNullWhenNoProfile() {
        appAt(ApplicationStatus.KYC_PENDING);
        events.add(event("7", "BORROWER"));

        List<EventView> views = flow.eventViews(1L);

        assertThat(views.get(0).actorName()).isNull();
    }

    /** countsByStatus maps the repository projection and omits statuses with no rows. */
    @Test
    void countsByStatusMapsProjectionAndOmitsAbsentStatuses() {
        when(applicationRepository.countGroupByStatus()).thenReturn(List.of(
                statusCount(ApplicationStatus.KYC_PENDING, 3L),
                statusCount(ApplicationStatus.ACTIVE, 5L)));

        Map<ApplicationStatus, Long> counts = flow.countsByStatus();

        assertThat(counts).hasSize(2)
                .containsEntry(ApplicationStatus.KYC_PENDING, 3L)
                .containsEntry(ApplicationStatus.ACTIVE, 5L)
                .doesNotContainKey(ApplicationStatus.CLOSED);
    }

    private ApplicationEvent event(String actorId, String actorRole) {
        ApplicationEvent e = new ApplicationEvent();
        e.setApplicationId(1L);
        e.setActorId(actorId);
        e.setActorRole(actorRole);
        e.setToStatus(ApplicationStatus.KYC_PENDING);
        e.setAt(Instant.now());
        return e;
    }

    private LoanApplicationRepository.StatusCount statusCount(ApplicationStatus status, Long count) {
        return new LoanApplicationRepository.StatusCount() {
            @Override
            public ApplicationStatus getStatus() {
                return status;
            }

            @Override
            public Long getCount() {
                return count;
            }
        };
    }

    /**
     * An ADMIN limit override governs the ceiling a reborrow carries (V69). Without this the
     * returning borrower re-inherits the PRIOR sanction, and since the offer journey enforces
     * sanctionedAmountPaise — not the eligible limit — a raised limit could never be drawn.
     */
    @Test
    void reapplyCarriesTheAdminLimitOverrideInsteadOfThePriorSanction() {
        actor("7", "BORROWER");
        LoanApplication prior = priorApp();
        prior.setSanctionedAmountPaise(1_250_000L);   // previously sanctioned Rs.12,500
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(15));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of());
        com.navix.loan.entity.CustomerLimitOverride ov = new com.navix.loan.entity.CustomerLimitOverride();
        ov.setCustomerId(7L);
        ov.setLimitPaise(2_000_000L);                 // admin raised them to Rs.20,000
        when(limitOverrideRepository.findById(7L)).thenReturn(Optional.of(ov));

        LoanApplication out = flow.reborrow();

        assertThat(out.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
        assertThat(out.getSanctionedAmountPaise()).isEqualTo(2_000_000L); // the override, not 1_250_000
        assertThat(out.getEligibleLimit()).isEqualTo(2_000_000L);
    }

    /**
     * A clean returning borrower whose prior file carried a credit sanction is re-sanctioned on the
     * spot (V47, decisions 45/46) — the ceiling, the account and the evidence come with them, so the
     * only thing they re-walk is the short offer journey. The repayment date is recomputed, never
     * copied: the prior one is in the past by definition.
     */
    @Test
    void reapplyCarriesTheSanctionEvidenceAndAccountForward() {
        actor("7", "BORROWER");
        LoanApplication prior = priorApp();
        prior.setSanctionedAmountPaise(2_500_000L);
        prior.setApprovedRepaymentDate(LocalDate.now().minusDays(15)); // long past
        prior.setDisbursalAccountNumber("123456789012");
        prior.setDisbursalIfsc("HDFC0001234");
        prior.setDisbursalAccountVerified(Boolean.TRUE);
        when(applicationRepository.findByCustomerId(7L)).thenReturn(List.of(prior));
        when(profileRepository.findByApplicationId(10L)).thenReturn(Optional.of(priorProfile()));
        Loan closed = loanAt(50L, LoanStatus.CLOSED, LocalDate.now().minusDays(15));
        when(loanRepository.findByCustomerId(7L)).thenReturn(List.of(closed));
        when(paymentRepository.findByLoanId(50L)).thenReturn(List.of());
        ApplicationVerification aadhaar = new ApplicationVerification();
        aadhaar.setApplicationId(10L);
        aadhaar.setCheckType(ApplicationVerificationService.AADHAAR);
        aadhaar.setStatus(ApplicationVerificationService.PASS);
        // Selfie and geo address are retaken on every reborrow, so neither is carried.
        ApplicationVerification selfie = new ApplicationVerification();
        selfie.setCheckType(ApplicationVerificationService.SELFIE);
        ApplicationVerification address = new ApplicationVerification();
        address.setCheckType(ApplicationVerificationService.ADDRESS);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(10L)).thenReturn(List.of(aadhaar, selfie, address));
        // …but the DigiLocker face crop is, so the retaken selfie can still be face-matched.
        com.navix.loan.entity.ApplicationDocument facePhoto = new com.navix.loan.entity.ApplicationDocument();
        facePhoto.setDocType(ApplicationVerificationService.AADHAAR_PHOTO);
        facePhoto.setS3ObjectKey("applications/10/AADHAAR_PHOTO.jpg");
        org.mockito.Mockito.lenient().when(documentRepository.findFirstByApplicationIdAndDocTypeOrderByIdDesc(
                10L, ApplicationVerificationService.AADHAAR_PHOTO)).thenReturn(Optional.of(facePhoto));

        LoanApplication out = flow.reborrow();

        assertThat(out.getStatus()).isEqualTo(ApplicationStatus.SANCTIONED);
        assertThat(out.getReappliedFrom()).isEqualTo(10L);
        assertThat(out.getSanctionedAmountPaise()).isEqualTo(2_500_000L);
        // The ceiling carries; the draw-down does not — they pick an amount again on screen one.
        assertThat(out.getAmountRequested()).isNull();
        assertThat(out.getApprovedRepaymentDate()).isAfter(LocalDate.now());
        assertThat(out.getDisbursalAccountNumber()).isEqualTo("123456789012");
        // …but they still confirm the destination, so it starts unchanged and unconfirmed.
        assertThat(out.getDisbursalAccountChanged()).isFalse();
        assertThat(out.getDisbursalConfirmedAt()).isNull();
        // The Aadhaar evidence is copied onto the new file so the journey can skip DigiLocker.
        ArgumentCaptor<ApplicationVerification> copied = ArgumentCaptor.forClass(ApplicationVerification.class);
        verify(verificationRepository).save(copied.capture());
        assertThat(copied.getValue().getCheckType()).isEqualTo(ApplicationVerificationService.AADHAAR);
        assertThat(copied.getValue().getMessage()).contains("Carried over from application 10");
        ArgumentCaptor<com.navix.loan.entity.ApplicationDocument> doc =
                ArgumentCaptor.forClass(com.navix.loan.entity.ApplicationDocument.class);
        verify(documentRepository).save(doc.capture());
        assertThat(doc.getValue().getDocType()).isEqualTo(ApplicationVerificationService.AADHAAR_PHOTO);
        assertThat(doc.getValue().getS3ObjectKey()).isEqualTo("applications/10/AADHAAR_PHOTO.jpg");
    }

    @Test
    void reopenAfterRescore_reopensADraftSourcedRejectAndClearsOnlyTheBureauBlock() {
        LoanApplication app = appAt(ApplicationStatus.REJECTED);
        actor("system", "ADMIN");
        ApplicationEvent rejectEvent = new ApplicationEvent();
        rejectEvent.setApplicationId(1L);
        rejectEvent.setFromStatus(ApplicationStatus.DRAFT);
        rejectEvent.setToStatus(ApplicationStatus.REJECTED);
        rejectEvent.setActorId("7");
        rejectEvent.setActorRole("BORROWER");
        rejectEvent.setAction("AUTO_REJECT_LOW_BUREAU_SCORE");
        rejectEvent.setAt(Instant.now().minusSeconds(60));
        events.add(rejectEvent);
        ApplicationRejection bureauBlock = new ApplicationRejection();
        bureauBlock.setApplicationId(1L);
        bureauBlock.setReasonCode(ApplicationRejection.LOW_BUREAU_SCORE);
        bureauBlock.setBlockedUntil(Instant.now().plus(Duration.ofDays(80)));
        when(rejectionRepository.findByApplicationIdAndReasonCode(1L, ApplicationRejection.LOW_BUREAU_SCORE))
                .thenReturn(List.of(bureauBlock));

        ApplicationFlowService.ReopenOutcome outcome = flow.reopenAfterRescore(1L, 540L, 560L, null);

        assertThat(outcome).isEqualTo(ApplicationFlowService.ReopenOutcome.REOPENED);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.KYC_PENDING);
        // Only the LOW_BUREAU_SCORE block was cleared — a MANUAL/SELF_EMPLOYED block is a different
        // row and was never touched (findByApplicationIdAndReasonCode is scoped to that reason code).
        assertThat(bureauBlock.getBlockedUntil()).isNull();
        ApplicationEvent lastEvent = events.get(events.size() - 1);
        assertThat(lastEvent.getFromStatus()).isEqualTo(ApplicationStatus.DRAFT);
        assertThat(lastEvent.getToStatus()).isEqualTo(ApplicationStatus.KYC_PENDING);
        assertThat(lastEvent.getAction()).isEqualTo("REOPEN_RESCORE");
        assertThat(lastEvent.getNotes()).contains("540").contains("560");
    }

    @Test
    void reopenAfterRescore_skipsWhenTheOriginalRejectDidNotComeFromDraft() {
        LoanApplication app = appAt(ApplicationStatus.REJECTED);
        actor("system", "ADMIN");
        // A later-stage staff verifications/BUREAU/retry reject, not the intake auto-reject.
        ApplicationEvent rejectEvent = new ApplicationEvent();
        rejectEvent.setApplicationId(1L);
        rejectEvent.setFromStatus(ApplicationStatus.CREDIT_EXEC_PENDING);
        rejectEvent.setToStatus(ApplicationStatus.REJECTED);
        rejectEvent.setActorId("staff-9");
        rejectEvent.setActorRole("ADMIN");
        rejectEvent.setAction("AUTO_REJECT_LOW_BUREAU_SCORE");
        rejectEvent.setAt(Instant.now().minusSeconds(60));
        events.add(rejectEvent);

        ApplicationFlowService.ReopenOutcome outcome = flow.reopenAfterRescore(1L, 540L, 560L, null);

        assertThat(outcome).isEqualTo(ApplicationFlowService.ReopenOutcome.SKIPPED);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        verify(rejectionRepository, org.mockito.Mockito.never())
                .findByApplicationIdAndReasonCode(any(), any());
    }

    private LoanApplication priorApp() {
        LoanApplication prior = new LoanApplication();
        prior.setId(10L);
        prior.setCustomerId(7L);
        prior.setStatus(ApplicationStatus.CLOSED); // terminal — reborrow allowed
        prior.setSalaryCreditDay(weekdayDay(30));
        return prior;
    }

    private CustomerProfile priorProfile() {
        CustomerProfile p = new CustomerProfile();
        p.setApplicationId(10L);
        p.setMonthlySalaryPaise(6_000_000L); // ₹60,000
        p.setCreditStarRating(new BigDecimal("4.0")); // good standing → pre-approvable
        return p;
    }

    private Loan loanAt(Long id, LoanStatus status, LocalDate dueDate) {
        Loan loan = new Loan();
        loan.setId(id);
        loan.setCustomerId(7L);
        loan.setStatus(status);
        loan.setDueDate(dueDate);
        return loan;
    }

    @Test
    void cancel_onlyAdminAndTheOwningBorrowerMay() {
        for (String role : new String[] {"CREDIT_EXECUTIVE", "ACCOUNTANT", "CREDIT_HEAD", "DISBURSEMENT_HEAD"}) {
            appAt(ApplicationStatus.DRAFT);
            actor("99", role);
            assertThatThrownBy(() -> flow.cancel(1L, "x"))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        }
        LoanApplication byAdmin = appAt(ApplicationStatus.DRAFT);
        actor("1", "ADMIN");
        assertThat(flow.cancel(1L, "x").getStatus()).isEqualTo(ApplicationStatus.CANCELLED);
        assertThat(byAdmin.getStatus()).isEqualTo(ApplicationStatus.CANCELLED);

        appAt(ApplicationStatus.DRAFT);
        actor("7", "BORROWER");
        assertThat(flow.cancel(1L, "x").getStatus()).isEqualTo(ApplicationStatus.CANCELLED);
    }
}
