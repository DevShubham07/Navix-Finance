package com.navix.loan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.navix.common.exception.BusinessException;
import com.navix.loan.domain.ApplicationStatus;
import com.navix.loan.entity.ApplicationVerification;
import com.navix.loan.entity.CustomerProfile;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.repository.ApplicationVerificationRepository;
import com.navix.loan.repository.CustomerProfileRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class JourneyServiceTest {

    private static final long APP = 1L;

    @Mock
    private LoanApplicationRepository applicationRepository;
    @Mock
    private CustomerProfileRepository profileRepository;
    @Mock
    private ApplicationVerificationRepository verificationRepository;
    @Mock
    private com.navix.loan.repository.ApplicationReferenceRepository referenceRepository;
    @Mock
    private com.navix.loan.repository.ApplicationDocumentRepository documentRepository;
    @Mock
    private MandateService mandateService;
    @Mock
    private AccountAggregatorService accountAggregator;

    private JourneyService journey;
    private LoanApplication app;

    @BeforeEach
    void setUp() {
        journey = new JourneyService(applicationRepository, profileRepository, verificationRepository,
                referenceRepository, documentRepository, mandateService, accountAggregator);
        app = new LoanApplication();
        app.setId(APP);
        app.setCustomerId(7L);
        app.setStatus(ApplicationStatus.DRAFT);
        lenient().when(applicationRepository.findById(APP)).thenReturn(Optional.of(app));
        lenient().when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of());
        lenient().when(documentRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of());
        lenient().when(applicationRepository.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private CustomerProfile through(JourneyService.Step step) {
        CustomerProfile p = new CustomerProfile();
        if (step.ordinal() > JourneyService.Step.START.ordinal()) p.setTermsAcceptedAt(Instant.now());
        if (step.ordinal() > JourneyService.Step.OTP.ordinal()) p.setMobile("9876543210");
        if (step.ordinal() > JourneyService.Step.EMPLOYMENT.ordinal()) p.setEmploymentStatus("SALARIED");
        if (step.ordinal() > JourneyService.Step.EMPLOYER.ordinal()) {
            p.setEmployer("Acme");
            p.setPreviousSalaryDate(LocalDate.of(2026, 7, 25));
            p.setMonthlySalaryPaise(5_000_000L);
        }
        if (step.ordinal() > JourneyService.Step.EMAIL.ordinal()) {
            p.setOfficialEmail("a@acme.com");
            // Screen 6 is finished only when both inboxes are proven — see JourneyService.emailsSettled.
            p.setPersonalEmailVerified(true);
            p.setOfficialEmailOtpVerified(true);
        }
        if (step.ordinal() > JourneyService.Step.BANK.ordinal()) {
            p.setSalaryAccountNumber("123456789");
            p.setSalaryIfsc("HDFC0001234");
        }
        // V75: the card screens are proven by the typed number + documents, not by verification rows.
        if (step.ordinal() > JourneyService.Step.AADHAAR.ordinal()) {
            p.setAadhaar("234567890124");
        }
        if (step.ordinal() > JourneyService.Step.PAN_CARD.ordinal()) {
            docs(ApplicationVerificationService.AADHAAR_CARD_FRONT, ApplicationVerificationService.AADHAAR_CARD_BACK,
                    ApplicationVerificationService.PAN_CARD_FRONT, ApplicationVerificationService.PAN_CARD_BACK);
        } else if (step.ordinal() > JourneyService.Step.AADHAAR.ordinal()) {
            docs(ApplicationVerificationService.AADHAAR_CARD_FRONT, ApplicationVerificationService.AADHAAR_CARD_BACK);
        }
        // Intake DigiLocker (any AADHAAR row) and the payslips check are proven by verification rows.
        List<ApplicationVerification> rows = new java.util.ArrayList<>();
        if (step.ordinal() > JourneyService.Step.DIGILOCKER.ordinal()) rows.add(check(ApplicationVerificationService.AADHAAR));
        if (step.ordinal() > JourneyService.Step.PAYSLIPS.ordinal()) rows.add(check(ApplicationVerificationService.SALARY));
        lenient().when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(rows);
        when(profileRepository.findByApplicationId(APP)).thenReturn(Optional.of(p));
        return p;
    }

    private void docs(String... types) {
        List<com.navix.loan.entity.ApplicationDocument> rows = java.util.Arrays.stream(types).map(t -> {
            com.navix.loan.entity.ApplicationDocument d = new com.navix.loan.entity.ApplicationDocument();
            d.setApplicationId(APP);
            d.setDocType(t);
            return d;
        }).toList();
        lenient().when(documentRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(rows);
    }

    @Test
    void heldAtEmailUntilBothInboxesAreProven() {
        CustomerProfile p = through(JourneyService.Step.BANK);

        p.setPersonalEmailVerified(null);
        assertThat(journey.current(APP).step()).isEqualTo("EMAIL");

        p.setPersonalEmailVerified(true);
        p.setOfficialEmailOtpVerified(null);
        assertThat(journey.current(APP).step()).isEqualTo("EMAIL");

        p.setOfficialEmailOtpVerified(true);
        assertThat(journey.current(APP).step()).isEqualTo("BANK");
    }

    @Test
    void anUndeliverableWorkEmailSettlesTheStepWithoutBeingVerified() {
        // The credit team picks it up from the REVIEW row; the borrower is not dead-ended on a code
        // box that will never arrive (revamp.md decision 10).
        CustomerProfile p = through(JourneyService.Step.BANK);
        p.setOfficialEmailOtpVerified(null);
        assertThat(journey.current(APP).step()).isEqualTo("EMAIL");

        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP))
                .thenReturn(List.of(check(ApplicationVerificationService.AADHAAR),
                        check(ApplicationVerificationService.OFFICIAL_EMAIL_OTP)));
        assertThat(journey.current(APP).step()).isEqualTo("BANK");
    }

    @Test
    void anUnreachablePersonalEmailIsNeverWavedThrough() {
        // Asymmetric on purpose: the personal address carries the sanction letter and statements, so
        // an undeliverable-work-email row must not settle it.
        CustomerProfile p = through(JourneyService.Step.BANK);
        p.setPersonalEmailVerified(null);
        // Never even consulted: the personal flag short-circuits, which is exactly the asymmetry.
        lenient().when(verificationRepository.findByApplicationIdOrderByIdAsc(APP))
                .thenReturn(List.of(check(ApplicationVerificationService.OFFICIAL_EMAIL_OTP)));

        assertThat(journey.current(APP).step()).isEqualTo("EMAIL");
    }

    @Test
    void advanceRefusesToRecordProgressPastEmailUntilItIsSettled() {
        CustomerProfile p = through(JourneyService.Step.BANK);
        p.setPersonalEmailVerified(null);

        // Guarded on >= EMAIL, so skipping screen 6's own call and jumping to BANK does not slip past.
        assertThatThrownBy(() -> journey.advance(APP, JourneyService.Step.BANK))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Verify both");
        assertThatThrownBy(() -> journey.advance(APP, JourneyService.Step.EMAIL))
                .isInstanceOf(BusinessException.class);
        assertThat(app.getJourneyStep()).isNull();

        // Earlier steps are unaffected.
        journey.advance(APP, JourneyService.Step.EMPLOYER);
        assertThat(app.getJourneyStep()).isEqualTo("EMPLOYER");

        p.setPersonalEmailVerified(true);
        journey.advance(APP, JourneyService.Step.EMAIL);
        assertThat(app.getJourneyStep()).isEqualTo("EMAIL");
    }

    @Test
    void emptyDraftStartsAtTheBeginning() {
        when(profileRepository.findByApplicationId(APP)).thenReturn(Optional.empty());
        assertThat(journey.current(APP).step()).isEqualTo("START");
        assertThat(journey.current(APP).route()).isEqualTo("/signup/start");
    }

    @Test
    void derivesTheFirstUnfinishedStepFromSavedData() {
        through(JourneyService.Step.EMPLOYER);
        assertThat(journey.current(APP).step()).isEqualTo("EMPLOYER");

        through(JourneyService.Step.BANK);
        assertThat(journey.current(APP).step()).isEqualTo("BANK");
    }

    @Test
    void payslipsThenConsent_areProvenByVerificationRows() {
        through(JourneyService.Step.PAYSLIPS);
        assertThat(journey.current(APP).step()).isEqualTo("PAYSLIPS");

        // Salary slips done → the Aadhaar-card screen (V75), not consent.
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP))
                .thenReturn(List.of(check(ApplicationVerificationService.AADHAAR), check(ApplicationVerificationService.SALARY)));
        assertThat(journey.current(APP).step()).isEqualTo("AADHAAR");

        CustomerProfile p = through(JourneyService.Step.PAN_CARD);
        assertThat(journey.current(APP).step()).isEqualTo("PAN_CARD");

        through(JourneyService.Step.CONSENT);
        assertThat(journey.current(APP).step()).isEqualTo("CONSENT");

        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR), check(ApplicationVerificationService.SALARY),
                check(ApplicationVerificationService.PAN)));
        assertThat(journey.current(APP).step()).isEqualTo("SUBMITTED");
        assertThat(p.getAadhaar()).isNotBlank();
    }

    @Test
    void aadhaarScreenNeedsTheNumberAndBothSides_panScreenNeedsBothSides() {
        CustomerProfile p = through(JourneyService.Step.AADHAAR);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP))
                .thenReturn(List.of(check(ApplicationVerificationService.AADHAAR), check(ApplicationVerificationService.SALARY)));

        // Number typed, no images yet.
        p.setAadhaar("234567890124");
        assertThat(journey.current(APP).step()).isEqualTo("AADHAAR");

        // One side only.
        docs(ApplicationVerificationService.AADHAAR_CARD_FRONT);
        assertThat(journey.current(APP).step()).isEqualTo("AADHAAR");

        // Both sides but the number was never saved.
        docs(ApplicationVerificationService.AADHAAR_CARD_FRONT, ApplicationVerificationService.AADHAAR_CARD_BACK);
        p.setAadhaar(null);
        assertThat(journey.current(APP).step()).isEqualTo("AADHAAR");

        p.setAadhaar("234567890124");
        assertThat(journey.current(APP).step()).isEqualTo("PAN_CARD");

        docs(ApplicationVerificationService.AADHAAR_CARD_FRONT, ApplicationVerificationService.AADHAAR_CARD_BACK,
                ApplicationVerificationService.PAN_CARD_FRONT);
        assertThat(journey.current(APP).step()).isEqualTo("PAN_CARD");

        // The DigiLocker-fallback pair is a different document and does not satisfy the intake screen.
        docs(ApplicationVerificationService.AADHAAR_FRONT, ApplicationVerificationService.AADHAAR_BACK,
                ApplicationVerificationService.PAN_CARD_FRONT, ApplicationVerificationService.PAN_CARD_BACK);
        assertThat(journey.current(APP).step()).isEqualTo("AADHAAR");
    }

    @Test
    void aStalePointerCannotSkipTheCardScreens() {
        // A borrower who was mid-flow when V75 shipped carries a CONSENT pointer; the documents are
        // missing, so the server must hold them on the Aadhaar screen rather than let them submit.
        through(JourneyService.Step.AADHAAR);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP))
                .thenReturn(List.of(check(ApplicationVerificationService.AADHAAR), check(ApplicationVerificationService.SALARY)));
        app.setJourneyStep("CONSENT");
        assertThat(journey.current(APP).step()).isEqualTo("AADHAAR");

        through(JourneyService.Step.PAN_CARD);
        assertThat(journey.current(APP).step()).isEqualTo("PAN_CARD");
    }

    @Test
    void theIntakeCountsTheTwoCardScreens() {
        through(JourneyService.Step.EMPLOYER);
        JourneyService.JourneyView view = journey.current(APP);
        assertThat(view.steps()).containsSequence("EMAIL", "DIGILOCKER", "BANK", "PAYSLIPS", "AADHAAR", "PAN_CARD", "CONSENT");
        assertThat(view.total()).isEqualTo(13);
        assertThat(JourneyService.Step.AADHAAR.route()).isEqualTo("/signup/aadhaar");
        assertThat(JourneyService.Step.PAN_CARD.route()).isEqualTo("/signup/pan-card");
    }

    @Test
    void passwordFollowsOtpAndSkippingItResumesAtEmployment() {
        through(JourneyService.Step.SET_PASSWORD);
        assertThat(journey.current(APP).step()).isEqualTo("SET_PASSWORD");

        app.setJourneyStep("SET_PASSWORD");
        assertThat(journey.current(APP).step()).isEqualTo("EMPLOYMENT");
    }

    @Test
    void pointerNeverDragsABorrowerBackwards() {
        through(JourneyService.Step.BANK);
        app.setJourneyStep("START");   // stale pointer from an older device
        assertThat(journey.current(APP).step()).isEqualTo("BANK");
    }

    @Test
    void advanceOnlyMovesForward() {
        through(JourneyService.Step.CONSENT);   // past screen 6, so the email gate is satisfied
        app.setJourneyStep("BANK");
        journey.advance(APP, JourneyService.Step.OTP);
        assertThat(app.getJourneyStep()).isEqualTo("BANK");

        journey.advance(APP, JourneyService.Step.CONSENT);
        assertThat(app.getJourneyStep()).isEqualTo("CONSENT");
    }

    @Test
    void submittedApplicationIsOutOfIntake() {
        app.setStatus(ApplicationStatus.KYC_PENDING);
        assertThat(journey.current(APP).step()).isEqualTo("DONE");
        assertThat(journey.current(APP).route()).isEqualTo("/loan/status");
    }

    // ---- the Phase-3 offer journey (V46) -----------------------------------

    @Test
    void aSanctionedApplicationStartsTheOfferJourney() {
        app.setStatus(ApplicationStatus.SANCTIONED);

        assertThat(journey.current(APP).step()).isEqualTo("OFFER_AMOUNT");
        assertThat(journey.current(APP).route()).isEqualTo("/loan/amount");
        assertThat(journey.current(APP).total()).isEqualTo(10);
        assertThat(journey.current(APP).steps()).doesNotContain("OFFER_ESIGN");
    }

    @Test
    void theOfferJourneyDerivesFromWhatTheBorrowerHasSaved() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setAmountRequested(1_500_000L);
        // Derivation steps over the repayment-date screen, which leaves no trace of its own.
        assertThat(journey.current(APP).step()).isEqualTo("OFFER_DIGILOCKER");

        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP))
                .thenReturn(List.of(check(ApplicationVerificationService.AADHAAR)));
        assertThat(journey.current(APP).step()).isEqualTo("OFFER_REFERENCES");

        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP))
                .thenReturn(List.of(new com.navix.loan.entity.ApplicationReference(),
                        new com.navix.loan.entity.ApplicationReference()));
        assertThat(journey.current(APP).step()).isEqualTo("OFFER_SELFIE");
    }

    /** A FAILED check still counts as attempted — Phase 3 failures pass through (decision 11). */
    @Test
    void aFailedOfferCheckDoesNotHoldTheBorrowerOnItsScreen() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setAmountRequested(1_500_000L);
        ApplicationVerification failed = check(ApplicationVerificationService.AADHAAR);
        failed.setStatus(ApplicationVerificationService.FAIL);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(failed));

        assertThat(journey.current(APP).step()).isEqualTo("OFFER_REFERENCES");
    }

    @Test
    void anIntakePointerLeftOnTheRowNeverHoldsBackTheOfferJourney() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setJourneyStep("BANK"); // an intake step, meaningless to the offer registry

        assertThat(journey.current(APP).step()).isEqualTo("OFFER_AMOUNT");
    }

    @Test
    void advanceResolvesAStepNameAgainstEitherRegistry() {
        // The controller takes the step as a string because both registries share one endpoint.
        journey.advance(APP, "OFFER_SELFIE");
        assertThat(app.getJourneyStep()).isEqualTo("OFFER_SELFIE");

        journey.advance(APP, "NOT_A_STEP"); // a stale client must not hard-fail
        assertThat(app.getJourneyStep()).isEqualTo("OFFER_SELFIE");
    }

    @Test
    void aLegacyEsignPointerResumesOnTheAgreementPage() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setAmountRequested(1_500_000L);
        app.setJourneyStep("OFFER_ESIGN");
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR),
                check(ApplicationVerificationService.SELFIE),
                check(ApplicationVerificationService.ADDRESS)));
        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP)).thenReturn(List.of(
                new com.navix.loan.entity.ApplicationReference(),
                new com.navix.loan.entity.ApplicationReference()));

        assertThat(journey.current(APP).step()).isEqualTo("OFFER_SANCTION_LETTER");
        assertThat(journey.current(APP).route()).isEqualTo("/loan/sanction-letter");
    }

    @Test
    void aReapplyWithCarriedIdentityNeverOffersDigiLockerAgain() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setReappliedFrom(99L);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR),
                check(ApplicationVerificationService.SELFIE),
                check(ApplicationVerificationService.ADDRESS)));
        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP)).thenReturn(List.of(
                new com.navix.loan.entity.ApplicationReference(),
                new com.navix.loan.entity.ApplicationReference()));

        assertThat(journey.current(APP).steps())
                .doesNotContain("OFFER_DIGILOCKER", "OFFER_REFERENCES", "OFFER_ESIGN", "OFFER_AADHAAR")
                // Selfie and geo address are walked on every reborrow (never carried).
                .contains("OFFER_SELFIE", "OFFER_ADDRESS");
        assertThat(journey.current(APP).total()).isEqualTo(8);
    }

    @Test
    void aReborrowWithNoAadhaarNumberIsHeldOnTheAadhaarStepWhateverThePointerSays() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setReappliedFrom(99L);
        app.setAmountRequested(1_500_000L);
        app.setJourneyStep("OFFER_SUMMARY");
        when(profileRepository.findByApplicationId(APP)).thenReturn(Optional.of(new CustomerProfile()));
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR)));
        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP)).thenReturn(List.of(
                new com.navix.loan.entity.ApplicationReference(),
                new com.navix.loan.entity.ApplicationReference()));

        var view = journey.current(APP);
        assertThat(view.step()).isEqualTo("OFFER_AADHAAR");
        assertThat(view.route()).isEqualTo("/loan/aadhaar");
        assertThat(view.steps()).contains("OFFER_AADHAAR", "OFFER_SELFIE", "OFFER_ADDRESS");
    }

    @Test
    void theAadhaarStepStaysListedOnceTheNumberIsTaken() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setReappliedFrom(99L);
        app.setAmountRequested(1_500_000L);
        CustomerProfile p = new CustomerProfile();
        p.setAadhaar("234123412346");
        when(profileRepository.findByApplicationId(APP)).thenReturn(Optional.of(p));
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR),
                check(ApplicationVerificationService.AADHAAR_NUMBER)));
        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP)).thenReturn(List.of(
                new com.navix.loan.entity.ApplicationReference(),
                new com.navix.loan.entity.ApplicationReference()));

        var view = journey.current(APP);
        assertThat(view.step()).isEqualTo("OFFER_SELFIE");
        assertThat(view.steps()).contains("OFFER_AADHAAR");
    }

    // ---- V74: staff "send the customer a link" reopen -----------------------

    /** A reopened row is excluded from {@code attemptedChecks}, so derivation sends the borrower right
     *  back to the screen staff just reopened instead of bouncing them past it. */
    @Test
    void aReopenedCheckIsIgnoredByDerivation() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setAmountRequested(1_500_000L);
        ApplicationVerification aadhaar = check(ApplicationVerificationService.AADHAAR);
        aadhaar.setReopenedAt(Instant.now());
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(aadhaar));

        assertThat(journey.current(APP).step()).isEqualTo("OFFER_DIGILOCKER");
    }

    /** {@code rewind} only moves the pointer back when it is genuinely ahead of the reopened step. */
    @Test
    void rewindMovesThePointerBackOnlyWhenItIsAhead() {
        app.setJourneyStep("OFFER_SANCTION_LETTER");
        journey.rewind(APP, JourneyService.OfferStep.OFFER_SELFIE);
        assertThat(app.getJourneyStep()).isEqualTo("OFFER_SELFIE");

        app.setJourneyStep("OFFER_DIGILOCKER"); // already behind the reopened step — leave it alone
        journey.rewind(APP, JourneyService.OfferStep.OFFER_SELFIE);
        assertThat(app.getJourneyStep()).isEqualTo("OFFER_DIGILOCKER");

        app.setJourneyStep(null);
        journey.rewind(APP, JourneyService.OfferStep.OFFER_SELFIE);
        assertThat(app.getJourneyStep()).isEqualTo("OFFER_SELFIE");

        app.setJourneyStep("BANK"); // an intake pointer, meaningless to the offer registry
        journey.rewind(APP, JourneyService.OfferStep.OFFER_SELFIE);
        assertThat(app.getJourneyStep()).isEqualTo("OFFER_SELFIE");
    }

    /**
     * The signature is the one offer step a mere row does not satisfy: esignInit writes PENDING as
     * soon as the provider session is minted, and before this the borrower who closed the Signzy tab
     * was derived straight onto the disbursal-account screen — six loans went out unsigned (Sep 2026).
     */
    @Test
    void aStartedButUnsignedESignHoldsTheBorrowerOnTheSanctionLetter() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setAmountRequested(1_500_000L);
        app.setJourneyStep("OFFER_DISBURSAL_ACCOUNT"); // the pointer the old derivation let them reach
        ApplicationVerification pending = check(ApplicationVerificationService.ESIGN);
        pending.setStatus(ApplicationVerificationService.PENDING);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR),
                check(ApplicationVerificationService.SELFIE),
                check(ApplicationVerificationService.ADDRESS),
                pending));
        when(verificationRepository.findByApplicationIdAndCheckType(APP, ApplicationVerificationService.ESIGN))
                .thenReturn(Optional.of(pending));
        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP)).thenReturn(List.of(
                new com.navix.loan.entity.ApplicationReference(),
                new com.navix.loan.entity.ApplicationReference()));

        assertThat(journey.current(APP).step()).isEqualTo("OFFER_SANCTION_LETTER");

        pending.setStatus(ApplicationVerificationService.PASS);
        assertThat(journey.current(APP).step()).isEqualTo("OFFER_DISBURSAL_ACCOUNT");
    }

    /** Home photos are gone: no step, no hold, and a stale pointer on the retired step just re-derives. */
    @Test
    void aStaleHomePhotosPointerFallsBackToDerivation() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setAmountRequested(1_500_000L);
        app.setJourneyStep("OFFER_HOME_PHOTOS");
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR),
                check(ApplicationVerificationService.SELFIE),
                check(ApplicationVerificationService.ADDRESS)));
        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP)).thenReturn(List.of(
                new com.navix.loan.entity.ApplicationReference(),
                new com.navix.loan.entity.ApplicationReference()));

        assertThat(journey.current(APP).step()).isEqualTo("OFFER_SANCTION_LETTER");
        assertThat(journey.current(APP).steps()).doesNotContain("OFFER_HOME_PHOTOS");
    }

    /** Signed before the step existed: never sent back for photos. */
    @Test
    void aSignedBorrowerGoesStraightToTheDisbursalAccount() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setAmountRequested(1_500_000L);
        ApplicationVerification esign = check(ApplicationVerificationService.ESIGN);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR),
                check(ApplicationVerificationService.SELFIE),
                check(ApplicationVerificationService.ADDRESS),
                esign));
        when(verificationRepository.findByApplicationIdAndCheckType(APP, ApplicationVerificationService.ESIGN))
                .thenReturn(Optional.of(esign));
        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP)).thenReturn(List.of(
                new com.navix.loan.entity.ApplicationReference(),
                new com.navix.loan.entity.ApplicationReference()));

        assertThat(journey.current(APP).step()).isEqualTo("OFFER_DISBURSAL_ACCOUNT");
    }

    // ---- Account Aggregator (flag bre-aa-enabled) ----

    @Test
    void aaOffLeavesTheIntakeJourneyUntouched() {
        // The mock answers enabled() == false: the AA step is neither derived nor listed, and a pointer on
        // BANK still resumes at PAYSLIPS with the same index/total as before the step existed.
        through(JourneyService.Step.PAYSLIPS);
        app.setJourneyStep("BANK");

        JourneyService.JourneyView view = journey.current(APP);

        assertThat(view.step()).isEqualTo("PAYSLIPS");
        assertThat(view.steps()).doesNotContain("ACCOUNT_AGGREGATOR").hasSize(JourneyService.Step.values().length - 2);
        assertThat(view.index()).isEqualTo(view.steps().indexOf("PAYSLIPS"));
    }

    @Test
    void aaOnHoldsTheBorrowerAfterThePanCardUntilConsentOrStatement() {
        when(accountAggregator.enabled()).thenReturn(true);
        through(JourneyService.Step.CONSENT);   // everything up to and including the card uploads
        app.setJourneyStep("PAN_CARD");

        assertThat(journey.current(APP).step()).isEqualTo("ACCOUNT_AGGREGATOR");
        assertThat(journey.current(APP).steps()).containsSequence("PAN_CARD", "ACCOUNT_AGGREGATOR", "CONSENT");

        // A stale pointer already past the step cannot skip it.
        app.setJourneyStep("CONSENT");
        assertThat(journey.current(APP).step()).isEqualTo("ACCOUNT_AGGREGATOR");

        when(accountAggregator.intakeSatisfied(APP)).thenReturn(true);
        app.setJourneyStep("PAN_CARD");
        assertThat(journey.current(APP).step()).isEqualTo("CONSENT");
    }

    // ---- intake DigiLocker (before the bank step) ----

    @Test
    void digilockerFollowsEmailAndAnyAadhaarRowSettlesIt() {
        through(JourneyService.Step.DIGILOCKER);
        assertThat(journey.current(APP).step()).isEqualTo("DIGILOCKER");
        assertThat(journey.current(APP).route()).isEqualTo("/signup/digilocker");

        // The manual-upload fallback writes a REVIEW row; any status counts.
        ApplicationVerification manual = check(ApplicationVerificationService.AADHAAR);
        manual.setStatus(ApplicationVerificationService.REVIEW);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(manual));
        assertThat(journey.current(APP).step()).isEqualTo("BANK");
    }

    @Test
    void aPointerCannotSkipDigilocker() {
        through(JourneyService.Step.DIGILOCKER);
        app.setJourneyStep("EMAIL");
        assertThat(journey.current(APP).step()).isEqualTo("DIGILOCKER");
    }

    @Test
    void aBorrowerAlreadyAtBankIsGrandfatheredPastDigilocker() {
        through(JourneyService.Step.DIGILOCKER);
        app.setJourneyStep("BANK");
        // No DigiLocker row, yet the borrower is not sent back: the pointer carries them on past BANK.
        assertThat(journey.current(APP).step()).isEqualTo("PAYSLIPS");
        assertThat(journey.digilockerOutstanding(app)).isFalse();

        app.setJourneyStep("EMAIL");
        assertThat(journey.digilockerOutstanding(app)).isTrue();
    }

    @Test
    void aLegacyDraftWithNoPointerButASavedBankAccountIsGrandfathered() {
        through(JourneyService.Step.PAYSLIPS);   // bank saved, no AADHAAR row, no pointer at all
        assertThat(app.getJourneyStep()).isNull();
        assertThat(journey.digilockerOutstanding(app)).isFalse();
        assertThat(journey.current(APP).step()).isEqualTo("PAYSLIPS");
    }

    @Test
    void advanceRefusesToPassDigilockerWithoutAnAadhaarRowUnlessGrandfathered() {
        through(JourneyService.Step.DIGILOCKER);

        assertThatThrownBy(() -> journey.advance(APP, JourneyService.Step.BANK))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("DIGILOCKER_REQUIRED");
        assertThat(app.getJourneyStep()).isNull();
        journey.advance(APP, JourneyService.Step.DIGILOCKER);   // the step itself is recordable
        assertThat(app.getJourneyStep()).isEqualTo("DIGILOCKER");

        // Grandfathered: pointer already at BANK.
        app.setJourneyStep("BANK");
        journey.advance(APP, JourneyService.Step.PAYSLIPS);
        assertThat(app.getJourneyStep()).isEqualTo("PAYSLIPS");

        // With the row, passing is fine.
        app.setJourneyStep("DIGILOCKER");
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP))
                .thenReturn(List.of(check(ApplicationVerificationService.AADHAAR)));
        journey.advance(APP, JourneyService.Step.BANK);
        assertThat(app.getJourneyStep()).isEqualTo("BANK");
    }

    @Test
    void anOldAaPointerCannotSkipPayslipsAadhaarAndPanCard() {
        // The AA step used to sit right after BANK, so a stored ACCOUNT_AGGREGATOR pointer would now
        // resolve to CONSENT by ordinal. PAYSLIPS is proven by data, so the borrower is held there.
        through(JourneyService.Step.PAYSLIPS);
        app.setJourneyStep("ACCOUNT_AGGREGATOR");
        assertThat(journey.current(APP).step()).isEqualTo("PAYSLIPS");
    }

    @Test
    void anAadhaarRowFromIntakeDropsTheOfferDigilockerStepOnlyWhenItPredatesTheSanction() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        Instant sanctioned = Instant.parse("2026-12-01T10:00:00Z");
        app.setSanctionedAt(sanctioned);
        ApplicationVerification row = check(ApplicationVerificationService.AADHAAR);
        row.setCreatedAt(sanctioned.minusSeconds(3600));
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(row));

        assertThat(journey.current(APP).steps()).doesNotContain("OFFER_DIGILOCKER");
        assertThat(journey.current(APP).total()).isEqualTo(9);

        // Done in the offer journey itself (after the sanction): still counted, the list is stable.
        row.setCreatedAt(sanctioned.plusSeconds(60));
        assertThat(journey.current(APP).steps()).contains("OFFER_DIGILOCKER");

        // A staff reopen keeps the step in the list so the borrower can redo it.
        row.setCreatedAt(sanctioned.minusSeconds(3600));
        row.setReopenedAt(Instant.now());
        assertThat(journey.current(APP).steps()).contains("OFFER_DIGILOCKER");
    }

    private void offerReadyForLetter() {
        app.setStatus(ApplicationStatus.SANCTIONED);
        app.setAmountRequested(1_500_000L);
        when(verificationRepository.findByApplicationIdOrderByIdAsc(APP)).thenReturn(List.of(
                check(ApplicationVerificationService.AADHAAR),
                check(ApplicationVerificationService.SELFIE),
                check(ApplicationVerificationService.ADDRESS)));
        when(referenceRepository.findByApplicationIdOrderBySlotAsc(APP)).thenReturn(List.of(
                new com.navix.loan.entity.ApplicationReference(),
                new com.navix.loan.entity.ApplicationReference()));
    }

    @Test
    void aaOffNeverRoutesTheOfferThroughAa() {
        offerReadyForLetter();

        JourneyService.JourneyView view = journey.current(APP);

        assertThat(view.step()).isEqualTo("OFFER_SANCTION_LETTER");
        assertThat(view.steps()).doesNotContain("OFFER_ACCOUNT_AGGREGATOR");
    }

    @Test
    void aaOffersTheStepBeforeTheLetterOnlyWhilePending() {
        offerReadyForLetter();
        when(accountAggregator.offerApplicable(APP)).thenReturn(true);
        when(accountAggregator.offerPending(APP)).thenReturn(true);
        app.setJourneyStep("OFFER_SANCTION_LETTER"); // a pointer already on the letter cannot skip it

        JourneyService.JourneyView view = journey.current(APP);
        assertThat(view.step()).isEqualTo("OFFER_ACCOUNT_AGGREGATOR");
        assertThat(view.route()).isEqualTo("/loan/account-aggregator");
        assertThat(view.steps()).contains("OFFER_ACCOUNT_AGGREGATOR");

        // Consent connected (or the attempts used up -> continue without): on to the letter.
        when(accountAggregator.offerPending(APP)).thenReturn(false);
        assertThat(journey.current(APP).step()).isEqualTo("OFFER_SANCTION_LETTER");

        // PASS at intake: the step is not part of this borrower's journey at all.
        when(accountAggregator.offerApplicable(APP)).thenReturn(false);
        assertThat(journey.current(APP).steps()).doesNotContain("OFFER_ACCOUNT_AGGREGATOR");
    }

    private static ApplicationVerification check(String type) {
        ApplicationVerification v = new ApplicationVerification();
        v.setApplicationId(APP);
        v.setCheckType(type);
        v.setStatus(ApplicationVerificationService.PASS);
        return v;
    }
}
