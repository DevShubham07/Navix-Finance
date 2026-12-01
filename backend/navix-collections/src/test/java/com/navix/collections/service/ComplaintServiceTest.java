package com.navix.collections.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.navix.collections.dto.ComplaintDtos.BorrowerComplaintView;
import com.navix.collections.entity.CollectionCase;
import com.navix.collections.entity.CollectionStageEvent;
import com.navix.collections.entity.Complaint;
import com.navix.collections.repository.CollectionCaseRepository;
import com.navix.collections.repository.ComplaintRepository;
import com.navix.common.exception.BusinessException;
import com.navix.common.exception.ResourceNotFoundException;
import com.navix.common.loan.LoanDirectory;
import com.navix.common.loan.LoanSummary;
import com.navix.common.notification.event.ComplaintRaisedEvent;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.staff.StaffDirectory;
import com.navix.common.staff.StaffSummary;
import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class ComplaintServiceTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String OK_TEXT = "The agent kept calling me at night.";

    @Mock
    private ComplaintRepository complaints;
    @Mock
    private CollectionCaseRepository caseRepository;
    @Mock
    private CollectionsService collectionsService;
    @Mock
    private LoanDirectory loanDirectory;
    @Mock
    private StaffDirectory staffDirectory;
    @Mock
    private ApplicationEventPublisher events;
    @Mock
    private com.navix.collections.repository.CollectionStageEventRepository stageEvents;

    private ComplaintService service;

    @BeforeEach
    void setUp() {
        service = new ComplaintService(complaints, caseRepository, collectionsService, loanDirectory,
                staffDirectory, events, stageEvents);
        service.setClock(Clock.fixed(ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, IST).toInstant(), IST));
        lenient().when(complaints.save(any(Complaint.class))).thenAnswer(i -> {
            Complaint c = i.getArgument(0);
            if (c.getId() == null) c.setId(41L);
            return c;
        });
        borrower("7");
    }

    @AfterEach
    void tearDown() {
        ActorContext.clear();
    }

    private static void borrower(String id) {
        ActorContext.set(new CurrentActor(id, "B", "BORROWER"));
    }

    private static void staff(String id, String role) {
        ActorContext.set(new CurrentActor(id, "S", role));
    }

    private void loanOf(Long loanId, Long customerId) {
        lenient().when(loanDirectory.findLoan(loanId)).thenReturn(Optional.of(new LoanSummary(loanId, customerId, 1L,
                "OVERDUE", 1L, 1L, 1L, 1L, null, null, "A", "P", "9", "E", "S", 1L, "B", false)));
    }

    private Complaint conduct(Long against) {
        Complaint c = new Complaint();
        c.setId(5L);
        c.setTicketNo("DBC-202612-5");
        c.setCategory("HARASSMENT_CONDUCT");
        c.setStatus(Complaint.IN_PROGRESS);
        c.setCustomerId(7L);
        c.setLoanId(2L);
        c.setAgainstStaffId(against);
        when(complaints.findById(5L)).thenReturn(Optional.of(c));
        return c;
    }

    @Test
    void aBorrowerRaisesOnTheirOwnLoanAndGetsATicket() {
        loanOf(2L, 7L);
        BorrowerComplaintView v = service.raiseAsBorrower("payment", 2L, "  " + OK_TEXT + "  ");
        assertThat(v.ticketNo()).matches("DBC-202612-41");
        assertThat(v.category()).isEqualTo("PAYMENT");
        assertThat(v.description()).isEqualTo(OK_TEXT);
        assertThat(v.resolution()).isNull();
        verify(events).publishEvent(any(ComplaintRaisedEvent.class));
    }

    @Test
    void aForeignLoanIdIsRefusedAsNotFound() {
        loanOf(2L, 99L); // belongs to someone else
        assertThatThrownBy(() -> service.raiseAsBorrower("PAYMENT", 2L, OK_TEXT))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(complaints, never()).save(any());
    }

    @Test
    void theCustomerIdIsTheJwtsNotTheRequests() {
        borrower("123");
        service.raiseAsBorrower("OTHER", null, OK_TEXT);
        org.mockito.ArgumentCaptor<Complaint> cap = org.mockito.ArgumentCaptor.forClass(Complaint.class);
        verify(complaints, org.mockito.Mockito.atLeastOnce()).save(cap.capture());
        assertThat(cap.getAllValues().get(0).getCustomerId()).isEqualTo(123L);
        assertThat(cap.getAllValues().get(0).getSource()).isEqualTo("BORROWER");
    }

    @Test
    void validationRejectsBadCategoryAndShortOrLongText() {
        for (String[] bad : new String[][] {{"BOGUS", OK_TEXT}, {"OTHER", "too short"}, {"OTHER", "x".repeat(2001)},
                {"OTHER", "          "}}) {
            assertThatThrownBy(() -> service.raiseAsBorrower(bad[0], null, bad[1]))
                    .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("INVALID_COMPLAINT");
        }
    }

    @Test
    void theSixthComplaintOfTheDayIsRefused() {
        when(complaints.countByCustomerIdAndSourceAndCreatedAtGreaterThanEqual(eq(7L), eq("BORROWER"), any()))
                .thenReturn(5L);
        assertThatThrownBy(() -> service.raiseAsBorrower("OTHER", null, OK_TEXT))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("TOO_MANY_COMPLAINTS");
    }

    @Test
    void borrowerEndpointsRefuseStaff() {
        staff("8", "ADMIN");
        assertThatThrownBy(() -> service.raiseAsBorrower("OTHER", null, OK_TEXT))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FORBIDDEN_ROLE");
        assertThatThrownBy(() -> service.listMine()).isInstanceOf(BusinessException.class);
    }

    @Test
    void aDsaIsRefusedEverywhereOnTheStaffSide() {
        staff("3", "DSA");
        assertThatThrownBy(() -> service.list(null, null, null, 0, 25)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.create(7L, 2L, "OTHER", OK_TEXT, null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.assign(5L, 9L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.updateStatus(5L, "RESOLVED", "done done")).isInstanceOf(BusinessException.class);
    }

    @Test
    void anAgencyExecutiveCanLogOnlyOnACaseItCanReach() {
        staff("20", "RECOVERY_EXECUTIVE");
        loanOf(2L, 7L);
        UUID caseId = UUID.randomUUID();
        CollectionCase c = new CollectionCase();
        c.setId(caseId);
        when(caseRepository.findFirstByLoanIdOrderByCreatedAtDesc(2L)).thenReturn(Optional.of(c));
        doThrow(new BusinessException("CASE_NOT_ASSIGNED", "no")).when(collectionsService).assertCaseAccessible(caseId);
        assertThatThrownBy(() -> service.create(7L, 2L, "OTHER", OK_TEXT, null))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("CASE_NOT_ASSIGNED");
        // and not at all without a case
        assertThatThrownBy(() -> service.create(7L, null, "OTHER", OK_TEXT, null))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("CASE_REQUIRED");
        verify(complaints, never()).save(any());
    }

    @Test
    void anAgencyHeadListsOnlyTheRecoveryBook() {
        staff("21", "RECOVERY_HEAD");
        when(caseRepository.recoveryBookLoanIds()).thenReturn(List.of(2L, 3L));
        when(complaints.search(any(), any(), any(), eq(true), eq(List.of(2L, 3L)), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of()));
        assertThat(service.list(null, null, null, 0, 25).total()).isZero();
        verify(complaints).search(any(), any(), any(), eq(true), eq(List.of(2L, 3L)), any());
    }

    @Test
    void anExecutiveWithNoCasesSeesNothing() {
        staff("9", "COLLECTION_EXECUTIVE");
        when(collectionsService.scopedCaseIdsOrNull()).thenReturn(Set.of());
        assertThat(service.list(null, null, null, 0, 25).rows()).isEmpty();
        verify(complaints, never()).search(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any());
    }

    @Test
    void theNamedStafferCannotResolveTheirOwnConductComplaint() {
        staff("9", "COLLECTION_HEAD"); // the Head is the one the complaint names
        conduct(9L);
        assertThatThrownBy(() -> service.updateStatus(5L, "RESOLVED", "Looked into it"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("SOD_VIOLATION");
    }

    @Test
    void whenNobodyIsNamedTheCaseOfficerStillCannotResolve() {
        staff("9", "COLLECTION_HEAD");
        conduct(null);
        CollectionCase cc = new CollectionCase();
        cc.setId(UUID.randomUUID());
        cc.setAssignedOfficerId(9L);
        when(caseRepository.findFirstByLoanIdOrderByCreatedAtDesc(2L)).thenReturn(Optional.of(cc));
        assertThatThrownBy(() -> service.updateStatus(5L, "RESOLVED", "Looked into it"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("SOD_VIOLATION");
    }

    @Test
    void anotherManagerResolvesAndTheCaseTrailIsWritten() {
        staff("1", "ADMIN");
        Complaint c = conduct(9L);
        CollectionCase cc = new CollectionCase();
        cc.setId(UUID.randomUUID());
        when(caseRepository.findFirstByLoanIdOrderByCreatedAtDesc(2L)).thenReturn(Optional.of(cc));
        var v = service.updateStatus(5L, "RESOLVED", "Officer counselled, calls stopped");
        assertThat(v.status()).isEqualTo("RESOLVED");
        assertThat(c.getResolvedBy()).isEqualTo(1L);
        verify(collectionsService).recordCaseEvent(eq(cc), eq(CollectionStageEvent.COMPLAINT_UPDATED), anyString(), any(), any());
    }

    @Test
    void executivesCannotAssignOrResolveAndIllegalMovesAreRefused() {
        staff("9", "COLLECTION_EXECUTIVE");
        assertThatThrownBy(() -> service.assign(5L, 9L)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("FORBIDDEN_ROLE");
        staff("1", "ADMIN");
        Complaint c = conduct(null);
        c.setStatus(Complaint.CLOSED);
        assertThatThrownBy(() -> service.updateStatus(5L, "RESOLVED", "Looked into it"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("ILLEGAL_TRANSITION");
    }

    @Test
    void aConductComplaintCannotBeAssignedToTheNamedStaffer() {
        staff("1", "ADMIN");
        conduct(9L);
        when(staffDirectory.findStaff(9L)).thenReturn(Optional.of(new StaffSummary(9L, "Sana", "COLLECTION_EXECUTIVE", true)));
        assertThatThrownBy(() -> service.assign(5L, 9L)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("SOD_VIOLATION");
        verify(collectionsService, never()).recordCaseEvent(any(), any(), any(), any(), any());
    }
}
