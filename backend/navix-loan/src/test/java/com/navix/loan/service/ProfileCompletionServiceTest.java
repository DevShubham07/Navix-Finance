package com.navix.loan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.navix.common.exception.BusinessException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.loan.domain.ApplicationStatus;
import com.navix.loan.entity.ApplicationEvent;
import com.navix.loan.entity.ApplicationVerification;
import com.navix.loan.entity.CustomerProfile;
import com.navix.loan.entity.LoanApplication;
import com.navix.loan.repository.ApplicationEventRepository;
import com.navix.loan.repository.ApplicationVerificationRepository;
import com.navix.loan.repository.CustomerProfileRepository;
import com.navix.loan.repository.LoanApplicationRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProfileCompletionServiceTest {

    // Verhoeff-valid test numbers (not real Aadhaar numbers).
    private static final String VALID = "234567890124";
    private static final String VALID_OTHER = "345678901238";

    @Mock private LoanApplicationRepository applicationRepo;
    @Mock private CustomerProfileRepository profileRepo;
    @Mock private ApplicationVerificationRepository verificationRepo;
    @Mock private ApplicationEventRepository eventRepo;
    @Mock private CustomerReviewService review;
    @Mock private ProfileChangeLogger changeLogger;
    @Mock private ProfileCompletionAttempts attempts;

    private ProfileCompletionService service;

    /** Customer 7: closed loan on application 10 (older) and application 11 (latest), both with profiles. */
    private LoanApplication older;
    private LoanApplication latest;
    private CustomerProfile olderProfile;
    private CustomerProfile latestProfile;

    @BeforeEach
    void setUp() {
        service = new ProfileCompletionService(applicationRepo, profileRepo, verificationRepo, eventRepo, review,
                changeLogger, attempts, new ObjectMapper());
        older = app(10L, ApplicationStatus.CLOSED, 50L);
        latest = app(11L, ApplicationStatus.CLOSED, 51L);
        olderProfile = profile(10L);
        latestProfile = profile(11L);
        lenient().when(applicationRepo.findByCustomerId(7L)).thenReturn(List.of(older, latest));
        lenient().when(profileRepo.findByApplicationId(10L)).thenReturn(Optional.of(olderProfile));
        lenient().when(profileRepo.findByApplicationId(11L)).thenReturn(Optional.of(latestProfile));
        lenient().when(profileRepo.findByApplicationIdIn(any())).thenReturn(List.of(olderProfile, latestProfile));
        lenient().when(verificationRepo.findByApplicationIdAndCheckType(anyLong(), anyString()))
                .thenReturn(Optional.empty());
        borrower("7");
    }

    @AfterEach
    void clear() {
        ActorContext.clear();
    }

    // ---- status -------------------------------------------------------------------------------

    @Test
    void statusReportsBothMissingForAnOldCase() {
        var st = service.status();
        assertThat(st.aadhaarMissing()).isTrue();
        assertThat(st.addressMissing()).isTrue();
        assertThat(st.missing()).isTrue();
    }

    @Test
    void aadhaarOnAnyEarlierRowCountsAsPresent() {
        olderProfile.setAadhaar(VALID);
        latestProfile.setCommHouseNo("12B");
        assertThat(service.status().missing()).isFalse();
    }

    @Test
    void statusIsClearForACustomerWithoutALoanOrStillInTheJourney() {
        older.setLoanId(null);
        latest.setLoanId(null);
        assertThat(service.status().missing()).isFalse();
        latest.setLoanId(51L);
        latest.setStatus(ApplicationStatus.SANCTIONED); // the offer journey owns both
        assertThat(service.status().missing()).isFalse();
    }

    @Test
    void prefillComesFromTheNewestDigilockerRowAndNeverCarriesTheNumber() {
        ApplicationVerification row = new ApplicationVerification();
        row.setDerived("{\"maskedAadhaar\":\"XXXXXXXX9012\",\"addressLine\":\"Flat 4\",\"city\":\"Gurugram\","
                + "\"state\":\"Haryana\",\"pincode\":\"122001\",\"landmark\":\"Mall\",\"district\":\"Gurgaon\"}");
        when(verificationRepo.findByApplicationIdAndCheckType(11L, "AADHAAR")).thenReturn(Optional.of(row));
        var p = service.status().prefill();
        assertThat(p.addressLine()).isEqualTo("Flat 4");
        assertThat(p.pincode()).isEqualTo("122001");
        assertThat(p.toString()).doesNotContain("9012");
    }

    // ---- borrower Aadhaar ---------------------------------------------------------------------

    @Test
    void invalidVerhoeffIsRefusedAndNothingIsWritten() {
        assertThatThrownBy(() -> service.completeAadhaar("234567890123"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "INVALID_AADHAAR");
        verify(profileRepo, never()).save(any());
    }

    @Test
    void attemptsAreCountedEvenWhenTheNumberIsRejected() {
        assertThatThrownBy(() -> service.completeAadhaar("nonsense")).isInstanceOf(BusinessException.class);
        verify(attempts).acquire(eq(7L), eq("7"), eq("BORROWER"), any());
    }

    @Test
    void rateLimitRefusalStopsBeforeAnyWrite() {
        org.mockito.Mockito.doThrow(new BusinessException("TOO_MANY_ATTEMPTS", "slow down"))
                .when(attempts).acquire(any(), any(), any(), any());
        assertThatThrownBy(() -> service.completeAadhaar(VALID))
                .hasFieldOrPropertyWithValue("code", "TOO_MANY_ATTEMPTS");
        verify(profileRepo, never()).save(any());
    }

    @Test
    void aValidNumberIsStoredOnTheLatestRowAndAudited() {
        service.completeAadhaar("2345 6789 0124");

        assertThat(latestProfile.getAadhaar()).isEqualTo(VALID);
        assertThat(olderProfile.getAadhaar()).isNull();
        ArgumentCaptor<ApplicationEvent> ev = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventRepo).save(ev.capture());
        assertThat(ev.getValue().getAction()).isEqualTo("AADHAAR_CAPTURED");
        assertThat(ev.getValue().getApplicationId()).isEqualTo(11L);
        assertThat(ev.getValue().getFromStatus()).isEqualTo(ev.getValue().getToStatus());
        assertThat(ev.getValue().getNotes()).doesNotContain(VALID);
        // The audit-trail value is masked, never the full number.
        verify(changeLogger).logIfChanged(7L, 11L, "aadhaar", null, "XXXXXXXX0124");
    }

    @Test
    void anExistingNumberLocksTheFieldEvenOnAnotherRow() {
        olderProfile.setAadhaar(VALID_OTHER);
        assertThatThrownBy(() -> service.completeAadhaar(VALID))
                .hasFieldOrPropertyWithValue("code", "AADHAAR_LOCKED");
        assertThat(latestProfile.getAadhaar()).isNull();
    }

    @Test
    void aFileStillInTheJourneyIsNotWrittenTo() {
        latest.setStatus(ApplicationStatus.SANCTIONED);
        assertThatThrownBy(() -> service.completeAadhaar(VALID))
                .hasFieldOrPropertyWithValue("code", "NOT_APPLICABLE");
    }

    @Test
    void aDuplicateIsFlaggedForStaffButTheBorrowerGetsTheSameQuietSuccess() {
        when(profileRepo.findOtherCustomerIdsByAadhaar(VALID, 7L)).thenReturn(List.of(99L));

        service.completeAadhaar(VALID); // returns void: nothing to learn from it

        verify(review).flagAadhaarDuplicate(11L, List.of(99L));
        assertThat(latestProfile.getAadhaar()).isEqualTo(VALID);
    }

    @Test
    void aMismatchAgainstTheProvidersMaskedNumberIsAReviewRowNeverARejection() {
        ApplicationVerification digilocker = new ApplicationVerification();
        digilocker.setDerived("{\"maskedAadhaar\":\"XXXXXXXX9999\"}");
        when(verificationRepo.findByApplicationIdAndCheckType(10L, "AADHAAR")).thenReturn(Optional.of(digilocker));

        service.completeAadhaar(VALID);

        ArgumentCaptor<ApplicationVerification> row = ArgumentCaptor.forClass(ApplicationVerification.class);
        verify(verificationRepo).save(row.capture());
        assertThat(row.getValue().getCheckType()).isEqualTo("AADHAAR_NUMBER");
        assertThat(row.getValue().getStatus()).isEqualTo("REVIEW");
        assertThat(row.getValue().getApplicationId()).isEqualTo(11L);
        assertThat(row.getValue().getDerived()).contains("XXXXXXXX0124").doesNotContain(VALID);
        assertThat(latest.getStatus()).isEqualTo(ApplicationStatus.CLOSED); // no transition
    }

    @Test
    void aMatchingMaskWritesNoReviewRow() {
        ApplicationVerification digilocker = new ApplicationVerification();
        digilocker.setDerived("{\"maskedAadhaar\":\"XXXXXXXX0124\"}");
        when(verificationRepo.findByApplicationIdAndCheckType(10L, "AADHAAR")).thenReturn(Optional.of(digilocker));

        service.completeAadhaar(VALID);

        verify(verificationRepo, never()).save(any());
    }

    // ---- communication address ----------------------------------------------------------------

    @Test
    void addressNeedsAHouseNumberAndASixDigitPin() {
        assertThatThrownBy(() -> service.saveCommAddress(addr(" ", "122001")))
                .hasFieldOrPropertyWithValue("code", "INVALID_ADDRESS");
        for (String bad : new String[] {"12200", "1220011", "022001", "12 001", "abcdef", null}) {
            assertThatThrownBy(() -> service.saveCommAddress(addr("12B", bad)))
                    .hasFieldOrPropertyWithValue("code", "INVALID_PINCODE");
        }
        verify(profileRepo, never()).save(any());
    }

    @Test
    void anOverlongFieldIsRefused() {
        var tooLong = new ProfileCompletionService.CommAddress("12B", "x".repeat(121), null, null, null, null, null,
                "122001");
        assertThatThrownBy(() -> service.saveCommAddress(tooLong))
                .hasFieldOrPropertyWithValue("code", "INVALID_ADDRESS");
    }

    @Test
    void aValidAddressIsTrimmedStoredOnTheLatestRowAndAudited() {
        service.saveCommAddress(new ProfileCompletionService.CommAddress(" 12B ", " Tower 2", "", null, "Gurugram",
                null, "Haryana", "122001"));

        assertThat(latestProfile.getCommHouseNo()).isEqualTo("12B");
        assertThat(latestProfile.getCommBuilding()).isEqualTo("Tower 2");
        assertThat(latestProfile.getCommStreet()).isNull();
        assertThat(latestProfile.commAddressLine()).isEqualTo("12B, Tower 2, Gurugram, Haryana, 122001");
        assertThat(olderProfile.getCommHouseNo()).isNull();
        ArgumentCaptor<ApplicationEvent> ev = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventRepo).save(ev.capture());
        assertThat(ev.getValue().getAction()).isEqualTo("COMM_ADDRESS_UPDATED");
        assertThat(ev.getValue().getNotes()).doesNotContain("12B").doesNotContain("122001");
    }

    @Test
    void theLatestRowIsTheNewestApplicationThatHasAProfile() {
        when(profileRepo.findByApplicationId(11L)).thenReturn(Optional.empty()); // draft without a profile yet
        service.saveCommAddress(addr("12B", "122001"));
        assertThat(olderProfile.getCommHouseNo()).isEqualTo("12B");
    }

    // ---- staff --------------------------------------------------------------------------------

    @Test
    void staffMayBeAdminOrCollectionsButNotDsaAgencyBorrowerOrOtherRoles() {
        for (String role : new String[] {"ADMIN", "COLLECTION_HEAD", "COLLECTION_EXECUTIVE"}) {
            ActorContext.set(new CurrentActor("5", "s", role));
            ProfileCompletionService.requireStaffEditor();
        }
        for (String role : new String[] {"DSA", "RECOVERY_HEAD", "RECOVERY_EXECUTIVE", "BORROWER", "CREDIT_HEAD",
                "TELECALLER", "ACCOUNTANT"}) {
            ActorContext.set(new CurrentActor("5", "s", role));
            assertThatThrownBy(() -> service.completeAadhaarByStaff(7L, VALID))
                    .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
            assertThatThrownBy(() -> service.saveCommAddressByStaff(7L, addr("12B", "122001")))
                    .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        }
        verify(profileRepo, never()).save(any());
    }

    @Test
    void staffSeeTheDuplicateAndMismatchFlagsAndAreNotThrottled() {
        ActorContext.set(new CurrentActor("5", "s", "COLLECTION_HEAD"));
        when(profileRepo.findOtherCustomerIdsByAadhaar(VALID, 7L)).thenReturn(List.of(99L));

        var out = service.completeAadhaarByStaff(7L, VALID);

        assertThat(out.duplicate()).isTrue();
        assertThat(out.mismatch()).isFalse();
        verify(attempts, never()).acquire(any(), any(), any(), any());
    }

    @Test
    void borrowerMethodsRefuseAStaffToken() {
        ActorContext.set(new CurrentActor("5", "s", "ADMIN"));
        assertThatThrownBy(() -> service.status()).hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        assertThatThrownBy(() -> service.completeAadhaar(VALID)).hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
    }

    @Test
    void aCustomerWhoNeverHadALoanCannotAddANumber() {
        older.setLoanId(null);
        latest.setLoanId(null);
        assertThatThrownBy(() -> service.completeAadhaar(VALID))
                .hasFieldOrPropertyWithValue("code", "NOT_APPLICABLE");
        assertThat(latestProfile.getAadhaar()).isNull();
    }

    @Test
    void theOfferJourneyMayAddTheAddressUntilTheSanctionLetterIsSigned() {
        latest.setStatus(ApplicationStatus.SANCTIONED);
        service.saveCommAddress(addr("12B", "122001"));
        assertThat(latestProfile.getCommHouseNo()).isEqualTo("12B");

        com.navix.loan.entity.ApplicationVerification signed = new com.navix.loan.entity.ApplicationVerification();
        signed.setStatus("PASS");
        when(verificationRepo.findByApplicationIdAndCheckType(11L, ApplicationVerificationService.ESIGN))
                .thenReturn(Optional.of(signed));
        assertThatThrownBy(() -> service.saveCommAddress(addr("99", "110001")))
                .hasFieldOrPropertyWithValue("code", "NOT_APPLICABLE");
        assertThat(latestProfile.getCommHouseNo()).isEqualTo("12B");
    }

    @Test
    void theAddressIsNotEditableWhileDisbursementIsPending() {
        latest.setStatus(ApplicationStatus.DISBURSEMENT_PENDING);
        assertThatThrownBy(() -> service.saveCommAddress(addr("12B", "122001")))
                .hasFieldOrPropertyWithValue("code", "NOT_APPLICABLE");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static void borrower(String id) {
        ActorContext.set(new CurrentActor(id, id, "BORROWER"));
    }

    private static ProfileCompletionService.CommAddress addr(String house, String pin) {
        return new ProfileCompletionService.CommAddress(house, null, null, null, null, null, null, pin);
    }

    private static LoanApplication app(Long id, ApplicationStatus status, Long loanId) {
        LoanApplication a = new LoanApplication();
        a.setId(id);
        a.setCustomerId(7L);
        a.setStatus(status);
        a.setLoanId(loanId);
        return a;
    }

    private static CustomerProfile profile(Long appId) {
        CustomerProfile p = new CustomerProfile();
        p.setApplicationId(appId);
        return p;
    }
}
