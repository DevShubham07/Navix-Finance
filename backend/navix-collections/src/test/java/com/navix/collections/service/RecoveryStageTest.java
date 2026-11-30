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
 * The Collection → Recovery handoff: a loan more than 7 days past due (DPD 8+) is the Recovery team's.
 * Collections keeps read access to it; only the stage's own team (or ADMIN) acts.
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

    private CollectionsService service;
    private final UUID caseId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new CollectionsService(caseRepository, interactionRepository, loanDirectory, staffDirectory,
                new DpdCalculator(), applicationActorDirectory, customerTrustDirectory, event -> {}, worklistQuery);
    }

    @AfterEach
    void tearDown() {
        ActorContext.clear();
    }

    private static void as(String id, String role) {
        ActorContext.set(new CurrentActor(id, role, role));
    }

    /** A case on loan 2 whose loan is {@code dpd} days past due today (IST), held by collection officer 9. */
    private CollectionCase caseAtDpd(int dpd) {
        CollectionCase c = new CollectionCase();
        c.setId(caseId);
        c.setLoanId(2L);
        c.setAssignedOfficerId(9L);
        when(caseRepository.findById(caseId)).thenReturn(Optional.of(c));
        LocalDate due = LocalDate.now(IST).minusDays(dpd);
        when(loanDirectory.findLoan(2L)).thenReturn(Optional.of(new LoanSummary(2L, 7L, 1L, "OVERDUE",
                800_000L, 705_600L, 1_040_000L, 1_040_000L, due.minusDays(27), due,
                "Asha Verma", "ABXXXXX34F", "9876543210", "Acme Corp", "SALARIED", 3_200_000L, "HDFC", false)));
        return c;
    }

    @Test
    void theRuleIsMoreThanSevenDaysPastDue() {
        assertThat(CollectionStage.RECOVERY_START_DPD).isEqualTo(8);
        assertThat(CollectionStage.of(0)).isEqualTo(CollectionStage.COLLECTION);
        assertThat(CollectionStage.of(7)).isEqualTo(CollectionStage.COLLECTION);
        assertThat(CollectionStage.of(8)).isEqualTo(CollectionStage.RECOVERY);
        assertThat(CollectionStage.RECOVERY.actionableBy("ADMIN")).isTrue();
        assertThat(CollectionStage.RECOVERY.actionableBy("COLLECTION_HEAD")).isFalse();
        assertThat(CollectionStage.COLLECTION.actionableBy("RECOVERY_EXECUTIVE")).isFalse();
        // Non-desk roles are decided by their own guards, not by the stage.
        assertThat(CollectionStage.RECOVERY.actionableBy("ACCOUNTANT")).isTrue();
    }

    @Test
    void aCollectionHeadCannotAssignARecoveryStageCase() {
        as("100", "COLLECTION_HEAD");
        caseAtDpd(8);
        assertThatThrownBy(() -> service.assignOfficer(caseId, 9L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "RECOVERY_STAGE");
        verify(caseRepository, never()).save(any());
    }

    @Test
    void aRecoveryHeadCannotAssignACollectionStageCase() {
        as("200", "RECOVERY_HEAD");
        caseAtDpd(7);
        assertThatThrownBy(() -> service.assignOfficer(caseId, 16L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "COLLECTION_STAGE");
    }

    @Test
    void aRecoveryHeadAssignsTheRecoveryOfficerAndLeavesTheCollectionOfficerAlone() {
        as("200", "RECOVERY_HEAD");
        CollectionCase c = caseAtDpd(20);
        when(staffDirectory.isActiveWithRole(16L, "RECOVERY_EXECUTIVE")).thenReturn(true);
        when(caseRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.assignOfficer(caseId, 16L);

        ArgumentCaptor<CollectionCase> saved = ArgumentCaptor.forClass(CollectionCase.class);
        verify(caseRepository).save(saved.capture());
        assertThat(saved.getValue().getRecoveryOfficerId()).isEqualTo(16L);
        assertThat(saved.getValue().getRecoveryAssignedAt()).isNotNull();
        assertThat(saved.getValue().getAssignedOfficerId()).isEqualTo(9L);
        assertThat(c.ownerFor(CollectionStage.RECOVERY)).isEqualTo(16L);
    }

    @Test
    void aRecoveryCaseCannotGoToACollectionExecutive() {
        as("200", "RECOVERY_HEAD");
        caseAtDpd(20);
        when(staffDirectory.isActiveWithRole(9L, "RECOVERY_EXECUTIVE")).thenReturn(false);
        assertThatThrownBy(() -> service.assignOfficer(caseId, 9L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "INVALID_OFFICER");
    }

    @Test
    void theCollectionExecutiveStillReadsAHandedOffCaseButCannotLogOnIt() {
        as("9", "COLLECTION_EXECUTIVE");
        CollectionCase c = caseAtDpd(20);
        c.setRecoveryOfficerId(16L);
        when(staffDirectory.findStaff(any())).thenReturn(Optional.empty());

        CaseDetailView detail = service.getCaseDetail(caseId);
        assertThat(detail.stage()).isEqualTo(CollectionStage.RECOVERY);
        assertThat(detail.assignedOfficerId()).isEqualTo(16L);
        assertThat(detail.collectionOfficerId()).isEqualTo(9L);

        assertThatThrownBy(() -> service.logInteraction(caseId, "CALL", "NO_ANSWER", null, null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "RECOVERY_STAGE");
        verify(interactionRepository, never()).save(any());
    }

    @Test
    void aRecoveryExecutiveWorksOnlyTheCasesTheyHoldAsRecoveryOfficer() {
        as("16", "RECOVERY_EXECUTIVE");
        CollectionCase c = caseAtDpd(20);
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
        caseAtDpd(30);
        when(interactionRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThat(service.logInteraction(caseId, "CALL", "NO_ANSWER", null, null)).isNotNull();
    }

    @Test
    void moneyOnARecoveryLoanIsApprovedByAdminNeverTheAgency() {
        caseAtDpd(20);
        as("15", "RECOVERY_HEAD");
        assertThatThrownBy(() -> service.assertMayApprove(caseId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "RECOVERY_ADMIN_APPROVAL");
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
    void theCollectionHeadStillApprovesCollectionStageMoney() {
        caseAtDpd(4);
        as("8", "COLLECTION_HEAD");
        service.assertMayApprove(caseId); // no throw
    }

    @Test
    void theAgencyLosesTheCaseOnceTheLoanCloses() {
        as("15", "RECOVERY_HEAD");
        CollectionCase c = new CollectionCase();
        c.setId(caseId);
        c.setLoanId(2L);
        c.setRecoveryOfficerId(16L);
        when(caseRepository.findById(caseId)).thenReturn(Optional.of(c));
        LocalDate due = LocalDate.now(IST).minusDays(30);
        when(loanDirectory.findLoan(2L)).thenReturn(Optional.of(new LoanSummary(2L, 7L, 1L, "CLOSED",
                800_000L, 705_600L, 1_040_000L, 0L, due.minusDays(27), due,
                "Asha Verma", "ABXXXXX34F", "9876543210", "Acme Corp", "SALARIED", 3_200_000L, "HDFC", false)));
        assertThatThrownBy(() -> service.getCaseDetail(caseId))
                .isInstanceOf(com.navix.common.exception.ResourceNotFoundException.class);
        // Internal staff still read the closed case.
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
}
