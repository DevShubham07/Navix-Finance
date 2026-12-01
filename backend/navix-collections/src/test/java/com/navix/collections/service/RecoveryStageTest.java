package com.navix.collections.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.collections.dto.CollectionsDtos.CaseDetailView;
import com.navix.collections.entity.CollectionCase;
import com.navix.collections.repository.CollectionCaseRepository;
import com.navix.collections.repository.CollectionStageEventRepository;
import com.navix.collections.repository.InteractionLogRepository;
import com.navix.common.collections.CollectionStage;
import com.navix.common.exception.BusinessException;
import com.navix.common.loan.LoanDirectory;
import com.navix.common.loan.LoanSummary;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.staff.StaffDirectory;
import com.navix.common.staff.StaffSummary;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * The Collection → Recovery handover (V111): nothing goes to Recovery by itself — the Collection Head (or
 * ADMIN) sends a case there, and only once its loan is more than 6 days past due. The collections team keeps
 * working a case it has sent; the external agency reaches only cases that were sent.
 */
@ExtendWith(MockitoExtension.class)
class RecoveryStageTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Mock private CollectionCaseRepository caseRepository;
    @Mock private InteractionLogRepository interactionRepository;
    @Mock private LoanDirectory loanDirectory;
    @Mock private StaffDirectory staffDirectory;
    @Mock private com.navix.common.loan.ApplicationActorDirectory applicationActorDirectory;
    @Mock private com.navix.common.loan.CustomerTrustDirectory customerTrustDirectory;
    @Mock private CollectionsWorklistQuery worklistQuery;
    @Mock private CollectionStageEventRepository stageEvents;

    private CollectionsService service;
    private final UUID caseId = UUID.randomUUID();
    private final List<Object> published = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new CollectionsService(caseRepository, interactionRepository, loanDirectory, staffDirectory,
                new DpdCalculator(), applicationActorDirectory, customerTrustDirectory, published::add, worklistQuery);
        service.setStageEvents(stageEvents);
    }

    @AfterEach
    void tearDown() {
        ActorContext.clear();
    }

    private static void as(String id, String role) {
        ActorContext.set(new CurrentActor(id, role, role));
    }

    private static LoanSummary loan(long id, String status, int dpd) {
        LocalDate due = LocalDate.now(IST).minusDays(dpd);
        return new LoanSummary(id, 7L, 1L, status, 800_000L, 705_600L, 1_040_000L, 1_040_000L, due.minusDays(27), due,
                "Asha Verma", "ABXXXXX34F", "9876543210", "Acme Corp", "SALARIED", 3_200_000L, "HDFC", false);
    }

    /** A case on loan 2, {@code dpd} days past due, held by collection officer 9; sent to Recovery or not. */
    private CollectionCase caseAt(int dpd, boolean sent) {
        CollectionCase c = new CollectionCase();
        c.setId(caseId);
        c.setLoanId(2L);
        c.setAssignedOfficerId(9L);
        if (sent) c.setSentToRecoveryAt(java.time.Instant.now());
        when(caseRepository.findById(caseId)).thenReturn(Optional.of(c));
        org.mockito.Mockito.lenient().when(loanDirectory.findLoan(2L)).thenReturn(Optional.of(loan(2L, "OVERDUE", dpd)));
        return c;
    }

    @Test
    void theStageIsTheHandoverNotTheDpd() {
        assertThat(CollectionStage.RECOVERY_START_DPD).isEqualTo(7);
        assertThat(CollectionStage.of(false)).isEqualTo(CollectionStage.COLLECTION);
        assertThat(CollectionStage.of(true)).isEqualTo(CollectionStage.RECOVERY);
        assertThat(CollectionStage.eligibleForRecovery(6)).isFalse();
        assertThat(CollectionStage.eligibleForRecovery(7)).isTrue();
        // Collections acts on both stages; the agency only on Recovery.
        assertThat(CollectionStage.RECOVERY.actionableBy("COLLECTION_HEAD")).isTrue();
        assertThat(CollectionStage.RECOVERY.actionableBy("COLLECTION_EXECUTIVE")).isTrue();
        assertThat(CollectionStage.COLLECTION.actionableBy("RECOVERY_EXECUTIVE")).isFalse();
        assertThat(CollectionStage.COLLECTION.actionableBy("RECOVERY_HEAD")).isFalse();
        assertThat(CollectionStage.RECOVERY.actionableBy("RECOVERY_HEAD")).isTrue();
        assertThat(CollectionStage.RECOVERY.actionableBy("ADMIN")).isTrue();
        assertThat(CollectionStage.RECOVERY.actionableBy("ACCOUNTANT")).isTrue();
    }

    @Test
    void aLoanFarPastDueStaysWithCollectionsUntilItIsSent() {
        CollectionCase c = caseAt(45, false);
        assertThat(c.stage()).isEqualTo(CollectionStage.COLLECTION);
        // The agency cannot reach it at all.
        as("15", "RECOVERY_HEAD");
        assertThatThrownBy(() -> service.getCaseDetail(caseId))
                .isInstanceOf(com.navix.common.exception.ResourceNotFoundException.class);
    }

    @Test
    void theCollectionHeadSendsAnEligibleLoanAndTheRecoveryHeadIsTold() {
        as("100", "COLLECTION_HEAD");
        CollectionCase c = new CollectionCase();
        c.setId(caseId);
        c.setLoanId(2L);
        c.setAssignedOfficerId(9L);
        when(loanDirectory.findLoans(List.of(2L))).thenReturn(Map.of(2L, loan(2L, "OVERDUE", 12)));
        when(caseRepository.findFirstByLoanIdOrderByCreatedAtDesc(2L)).thenReturn(Optional.of(c));
        when(caseRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = service.sendToRecovery(List.of(2L), "Unreachable for a week");

        assertThat(result.sent()).containsExactly(2L);
        assertThat(result.skipped()).isEmpty();
        assertThat(c.getSentToRecoveryAt()).isNotNull();
        assertThat(c.getSentToRecoveryBy()).isEqualTo(100L);
        assertThat(c.getAssignedOfficerId()).isEqualTo(9L); // the collection officer keeps the case
        assertThat(c.getRecoveryOfficerId()).isNull();      // the Recovery Head's "Unallocated"
        ArgumentCaptor<com.navix.collections.entity.CollectionStageEvent> ev =
                ArgumentCaptor.forClass(com.navix.collections.entity.CollectionStageEvent.class);
        verify(stageEvents).save(ev.capture());
        assertThat(ev.getValue().getAction()).isEqualTo("SENT_TO_RECOVERY");
        assertThat(ev.getValue().getDpd()).isEqualTo(12);
        assertThat(ev.getValue().getNote()).isEqualTo("Unreachable for a week");
        assertThat(published).anyMatch(e -> e instanceof com.navix.common.notification.event.CaseSentToRecoveryEvent);
    }

    @Test
    void onlyLiveLoansMoreThanSixDaysPastDueCanBeSent() {
        as("100", "COLLECTION_HEAD");
        CollectionCase sent = new CollectionCase();
        sent.setLoanId(4L);
        sent.setSentToRecoveryAt(java.time.Instant.now());
        when(loanDirectory.findLoans(List.of(1L, 3L, 4L, 5L))).thenReturn(Map.of(
                1L, loan(1L, "OVERDUE", 6), 3L, loan(3L, "CLOSED", 40), 4L, loan(4L, "OVERDUE", 20)));
        when(caseRepository.findFirstByLoanIdOrderByCreatedAtDesc(4L)).thenReturn(Optional.of(sent));

        var result = service.sendToRecovery(List.of(1L, 3L, 4L, 5L), null);

        assertThat(result.sent()).isEmpty();
        assertThat(result.skipped()).extracting(s -> s.loanId() + ":" + s.code()).containsExactly(
                "1:NOT_ELIGIBLE_FOR_RECOVERY", "3:LOAN_NOT_LIVE", "4:ALREADY_IN_RECOVERY", "5:LOAN_NOT_FOUND");
        verify(stageEvents, never()).save(any());
    }

    @Test
    void neitherTheCollectionExecutiveNorTheAgencySendsToRecovery() {
        for (String role : new String[] {"COLLECTION_EXECUTIVE", "RECOVERY_HEAD", "RECOVERY_EXECUTIVE", "ACCOUNTANT"}) {
            as("9", role);
            assertThatThrownBy(() -> service.sendToRecovery(List.of(2L), null))
                    .as(role).isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
            assertThatThrownBy(() -> service.recallFromRecovery(caseId, "x"))
                    .as(role).isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", "FORBIDDEN_ROLE");
        }
    }

    @Test
    void recallTakesTheCaseOutOfTheAgencysReachAndNeedsAReason() {
        CollectionCase c = caseAt(20, true);
        c.setRecoveryOfficerId(16L);
        as("100", "COLLECTION_HEAD");
        assertThatThrownBy(() -> service.recallFromRecovery(caseId, "  "))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", "REASON_REQUIRED");
        when(caseRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(staffDirectory.findStaff(any())).thenReturn(Optional.empty());

        CaseDetailView detail = service.recallFromRecovery(caseId, "Borrower agreed to pay on salary day");

        assertThat(detail.stage()).isEqualTo(CollectionStage.COLLECTION);
        assertThat(c.getRecoveryOfficerId()).isNull();
        assertThat(c.getAssignedOfficerId()).isEqualTo(9L);
        verify(stageEvents).save(org.mockito.ArgumentMatchers.argThat(e -> "RECALLED".equals(e.getAction())));
        as("15", "RECOVERY_HEAD");
        assertThatThrownBy(() -> service.getCaseDetail(caseId))
                .isInstanceOf(com.navix.common.exception.ResourceNotFoundException.class);
        as("100", "COLLECTION_HEAD");
        assertThatThrownBy(() -> service.recallFromRecovery(caseId, "again"))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", "NOT_IN_RECOVERY");
    }

    @Test
    void theCollectionExecutiveKeepsWorkingACaseSentToRecovery() {
        as("9", "COLLECTION_EXECUTIVE");
        CollectionCase c = caseAt(20, true);
        c.setRecoveryOfficerId(16L);
        when(staffDirectory.findStaff(any())).thenReturn(Optional.empty());

        CaseDetailView detail = service.getCaseDetail(caseId);
        assertThat(detail.stage()).isEqualTo(CollectionStage.RECOVERY);
        assertThat(detail.assignedOfficerId()).isEqualTo(9L);   // their own team's slot
        assertThat(detail.recoveryOfficerId()).isEqualTo(16L);

        when(interactionRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThat(service.logInteraction(caseId, "CALL", "NO_ANSWER", null, null).getLoggedByStaffId()).isEqualTo(9L);
    }

    @Test
    void theCollectionHeadStillAssignsTheCollectionOfficerOnARecoveryCase() {
        as("100", "COLLECTION_HEAD");
        CollectionCase c = caseAt(20, true);
        c.setRecoveryOfficerId(16L);
        when(staffDirectory.isActiveWithRole(11L, "COLLECTION_EXECUTIVE")).thenReturn(true);
        when(caseRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.assignOfficer(caseId, 11L);

        assertThat(c.getAssignedOfficerId()).isEqualTo(11L);
        assertThat(c.getRecoveryOfficerId()).isEqualTo(16L); // the agency's allocation is untouched
    }

    @Test
    void theRecoveryHeadAllocatesOnlyCasesThatWereSent() {
        as("200", "RECOVERY_HEAD");
        caseAt(30, false);
        assertThatThrownBy(() -> service.assignOfficer(caseId, 16L))
                .isInstanceOf(com.navix.common.exception.ResourceNotFoundException.class);
        verify(caseRepository, never()).save(any());
    }

    @Test
    void theRecoveryHeadAllocatesTheRecoveryOfficerAndLeavesTheCollectionOfficerAlone() {
        as("200", "RECOVERY_HEAD");
        CollectionCase c = caseAt(20, true);
        when(staffDirectory.isActiveWithRole(16L, "RECOVERY_EXECUTIVE")).thenReturn(true);
        when(caseRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.assignOfficer(caseId, 16L);

        assertThat(c.getRecoveryOfficerId()).isEqualTo(16L);
        assertThat(c.getRecoveryAssignedAt()).isNotNull();
        assertThat(c.getAssignedOfficerId()).isEqualTo(9L);
    }

    @Test
    void aRecoveryCaseCannotBeAllocatedToACollectionExecutiveByTheRecoveryHead() {
        as("200", "RECOVERY_HEAD");
        caseAt(20, true);
        when(staffDirectory.isActiveWithRole(9L, "RECOVERY_EXECUTIVE")).thenReturn(false);
        assertThatThrownBy(() -> service.assignOfficer(caseId, 9L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "INVALID_OFFICER");
    }

    @Test
    void adminPicksTheSlotFromTheOfficersRole() {
        as("1", "ADMIN");
        CollectionCase c = caseAt(20, true);
        when(staffDirectory.isActiveWithRole(16L, "RECOVERY_EXECUTIVE")).thenReturn(true);
        when(staffDirectory.isActiveWithRole(11L, "RECOVERY_EXECUTIVE")).thenReturn(false);
        when(staffDirectory.isActiveWithRole(11L, "COLLECTION_EXECUTIVE")).thenReturn(true);
        when(caseRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        service.assignOfficer(caseId, 16L);
        service.assignOfficer(caseId, 11L);
        assertThat(c.getRecoveryOfficerId()).isEqualTo(16L);
        assertThat(c.getAssignedOfficerId()).isEqualTo(11L);
    }

    @Test
    void aRecoveryExecutiveWorksOnlyTheCasesTheyHoldAsRecoveryOfficer() {
        as("16", "RECOVERY_EXECUTIVE");
        CollectionCase c = caseAt(20, true);
        assertThatThrownBy(() -> service.logInteraction(caseId, "CALL", "NO_ANSWER", null, null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "CASE_NOT_ASSIGNED");

        c.setRecoveryOfficerId(16L);
        when(interactionRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThat(service.logInteraction(caseId, "CALL", "NO_ANSWER", null, null).getLoggedByStaffId())
                .isEqualTo(16L);
    }

    @Test
    void adminActsOnEitherStage() {
        as("1", "ADMIN");
        caseAt(30, true);
        when(interactionRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThat(service.logInteraction(caseId, "CALL", "NO_ANSWER", null, null)).isNotNull();
    }

    @Test
    void moneyOnARecoveryCaseIsApprovedByAdminOnly() {
        caseAt(20, true);
        for (String role : new String[] {"RECOVERY_HEAD", "COLLECTION_HEAD"}) {
            as("15", role);
            assertThatThrownBy(() -> service.assertMayApprove(caseId))
                    .as(role).isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", "RECOVERY_ADMIN_APPROVAL");
        }
        as("1", "ADMIN");
        service.assertMayApprove(caseId); // no throw
    }

    @Test
    void theRecoveryHeadIsNotASettlementOrPaymentApproverAtAll() throws Exception {
        // The approver lists themselves exclude the agency — not only the stage check downstream.
        for (Class<?> svc : new Class<?>[] {SettlementService.class, CollectionPaymentService.class}) {
            java.lang.reflect.Field f = svc.getDeclaredField("HEAD_ROLES");
            f.setAccessible(true);
            assertThat((String[]) f.get(null)).containsExactly("COLLECTION_HEAD");
        }
    }

    @Test
    void theCollectionHeadStillApprovesCollectionStageMoneyAtAnyDpd() {
        caseAt(40, false);
        as("8", "COLLECTION_HEAD");
        service.assertMayApprove(caseId); // no throw
    }

    @Test
    void theAgencyLosesTheCaseOnceTheLoanCloses() {
        as("15", "RECOVERY_HEAD");
        CollectionCase c = caseAt(30, true);
        c.setRecoveryOfficerId(16L);
        when(loanDirectory.findLoan(2L)).thenReturn(Optional.of(loan(2L, "CLOSED", 30)));
        assertThatThrownBy(() -> service.getCaseDetail(caseId))
                .isInstanceOf(com.navix.common.exception.ResourceNotFoundException.class);
        as("1", "ADMIN");
        when(staffDirectory.findStaff(any())).thenReturn(Optional.empty());
        assertThat(service.getCaseDetail(caseId).loanId()).isEqualTo(2L);
    }

    @Test
    void theOfficerPickerFollowsTheCallersTeamAndAllListsBoth() {
        StaffSummary coll = new StaffSummary(9L, "Sana", "COLLECTION_EXECUTIVE", true);
        StaffSummary rec = new StaffSummary(16L, "Isha", "RECOVERY_EXECUTIVE", true);
        when(staffDirectory.listActive("COLLECTION_EXECUTIVE")).thenReturn(List.of(coll));
        when(staffDirectory.listActive("RECOVERY_EXECUTIVE")).thenReturn(List.of(rec));

        as("200", "RECOVERY_HEAD");
        assertThat(service.assignableOfficers(null)).containsExactly(rec);
        assertThat(service.assignableOfficers("ALL")).containsExactly(rec); // pinned to Recovery

        as("100", "COLLECTION_HEAD");
        assertThat(service.assignableOfficers(null)).containsExactly(coll);
        assertThat(service.assignableOfficers("RECOVERY")).containsExactly(rec);
        assertThat(service.assignableOfficers("ALL")).containsExactly(coll, rec);
    }

    @Test
    void aRecoveryRoleIsPinnedToTheRecoveryStage() {
        as("200", "RECOVERY_HEAD");
        assertThat(service.pinnedStageOrNull()).isEqualTo(CollectionStage.RECOVERY);
        ActorContext.set(new CurrentActor("1", "Admin", "ADMIN", "RECOVERY_EXECUTIVE"));
        assertThat(service.pinnedStageOrNull()).isEqualTo(CollectionStage.RECOVERY);
        as("100", "COLLECTION_HEAD");
        assertThat(service.pinnedStageOrNull()).isNull();
    }
    @Test
    void theAgencyNeverSeesMandateOrDebitDataOnTheWorklistButStillSeesAnOpenComplaint() {
        when(worklistQuery.pageIds(any(), any(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt(), any(), any())).thenReturn(List.of(2L));
        when(loanDirectory.findLoans(List.of(2L))).thenReturn(Map.of(2L, loan(2L, "OVERDUE", 10)));
        java.time.Instant at = java.time.Instant.now();
        when(worklistQuery.enachFor(List.of(2L))).thenReturn(Map.of(2L,
                new CollectionsWorklistQuery.EnachInfo("ACTIVE", "FAILED", at, true)));

        as("100", "COLLECTION_HEAD");
        var head = service.worklistPage(null, null, null, null, null, 1, 25, null, null, Map.of()).rows().get(0);
        assertThat(head.mandateStatus()).isEqualTo("ACTIVE");
        assertThat(head.lastDebitStatus()).isEqualTo("FAILED");
        assertThat(head.lastDebitAt()).isEqualTo(at);
        assertThat(head.openComplaint()).isTrue();

        as("200", "RECOVERY_HEAD");
        var agency = service.worklistPage(null, null, null, null, null, 1, 25, null, null, Map.of()).rows().get(0);
        assertThat(agency.mandateStatus()).isNull();
        assertThat(agency.lastDebitStatus()).isNull();
        assertThat(agency.lastDebitAt()).isNull();
        assertThat(agency.openComplaint()).isTrue();
    }

    @Test
    void theAgencyCannotFilterOrFacetOnMandateStatus() {
        as("200", "RECOVERY_HEAD");
        assertThat(service.worklistFacet("enachStatus", null, null, null, null, null, null, Map.of()).values()).isEmpty();
        service.worklistPage(null, null, null, null, null, 1, 25, null, null, Map.of("f.enachStatus", "in:FAILED"));
        ArgumentCaptor<com.navix.common.query.FilterSpec> spec = ArgumentCaptor.forClass(com.navix.common.query.FilterSpec.class);
        verify(worklistQuery).count(any(), spec.capture());
        assertThat(spec.getValue().get("enachStatus")).isNull();
    }
}
