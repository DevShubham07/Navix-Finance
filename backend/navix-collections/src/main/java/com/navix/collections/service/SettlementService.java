package com.navix.collections.service;

import com.navix.collections.dto.CollectionsDtos.SettlementView;
import com.navix.collections.entity.CollectionCase;
import com.navix.collections.entity.Settlement;
import com.navix.collections.entity.SettlementStatus;
import com.navix.collections.repository.CollectionCaseRepository;
import com.navix.collections.repository.SettlementRepository;
import com.navix.common.exception.BusinessException;
import com.navix.common.exception.ResourceNotFoundException;
import com.navix.common.loan.LoanDirectory;
import com.navix.common.loan.LoanDues;
import com.navix.common.loan.LoanSummary;
import com.navix.common.notification.event.SettlementApprovedEvent;
import com.navix.common.notification.event.SettlementProposedEvent;
import com.navix.common.notification.event.SettlementRejectedEvent;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.common.staff.StaffDirectory;
import com.navix.common.staff.StaffSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Maker-checker workflow for partial settlements: a collections officer PROPOSES
 * and the Collections Head APPROVES. Proposer and approver must be different
 * staff (separation of duties). The acting identity is read from
 * {@link ActorContext} as the real {@code staff_user.id} (a bigint) and stored
 * directly; views resolve those ids to names via {@link StaffDirectory}.
 *
 * <p>All amounts are integer paise.
 */
@Service
@RequiredArgsConstructor
public class SettlementService {

    // Proposers: either team's executives or heads; approvers: the two heads. Which team may act on a
    // given settlement is its case's CollectionStage (Recovery once the Collection Head sent it there).
    private static final String[] DESK_ROLES = {"COLLECTION_EXECUTIVE", "COLLECTION_HEAD",
            "RECOVERY_EXECUTIVE", "RECOVERY_HEAD"};
    // Who decides money: the Collection Head (collection-stage loans) and ADMIN (always passes
    // requireOneOf; the only approver on recovery-stage loans — assertMayApprove). Never the external
    // recovery agency, which proposes and records but never approves.
    private static final String[] HEAD_ROLES = {"COLLECTION_HEAD"};

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** Stateless; DPD on the settlements register is computed on read like everywhere else. */
    private static final DpdCalculator DPD = new DpdCalculator();

    private final SettlementRepository settlementRepository;
    private final CollectionCaseRepository caseRepository;
    private final StaffDirectory staffDirectory;
    private final LoanDirectory loanDirectory;
    private final ApplicationEventPublisher eventPublisher;
    private final CollectionsService collectionsService;

    /** Authorise the current actor against one of {@code roles} (ADMIN always passes). */
    private static void requireOneOf(String... roles) {
        String role = ActorContext.get().role();
        if ("ADMIN".equals(role)) {
            return;
        }
        for (String r : roles) {
            if (r.equals(role)) {
                return;
            }
        }
        throw new BusinessException("FORBIDDEN_ROLE",
                "This action requires one of: " + String.join(", ", roles));
    }

    /**
     * Readers of the settlement list: any staff role but DSA. The list carries collection case ids,
     * which open the borrower's case detail, so the DSA firewall applies here as well.
     */
    private static void requireNonDsaStaff() {
        String role = ActorContext.get().role();
        if (role == null || "BORROWER".equals(role) || "ANONYMOUS".equals(role) || "DSA".equals(role)) {
            throw new BusinessException("FORBIDDEN_ROLE", "Staff role required");
        }
    }

    /** The acting staff id (a real bigint) from the current actor. */
    private static long actorStaffId() {
        try {
            return Long.parseLong(ActorContext.get().id());
        } catch (NumberFormatException e) {
            throw new BusinessException("ACTOR_NOT_STAFF",
                    "The acting identity is not a real staff id; sign in as staff");
        }
    }

    /**
     * Officer proposes a partial settlement on a case. {@code proposedBy} is the
     * current actor's staff id; the settlement opens un-approved.
     *
     * @param caseId                the collection case
     * @param settlementAmountPaise the agreed settlement amount, in paise
     */
    @Transactional
    public SettlementView propose(UUID caseId, long settlementAmountPaise) {
        // A collections officer (or the Head/ADMIN) proposes; not just any staff actor.
        requireOneOf(DESK_ROLES);
        collectionsService.assertCaseActionable(caseId);
        CollectionCase c = caseRepository.findById(caseId)
                .orElseThrow(() -> new ResourceNotFoundException("CollectionCase", String.valueOf(caseId)));
        Settlement s = new Settlement();
        s.setCollectionCaseId(caseId);
        s.setSettlementAmount(settlementAmountPaise);
        s.setProposedBy(actorStaffId());
        s.setCreatedAt(Instant.now());
        Settlement saved = settlementRepository.save(s);
        trail(com.navix.collections.entity.CollectionStageEvent.SETTLEMENT_PROPOSED, saved);
        publishSettlement(saved, c.getLoanId(), false);
        return toView(saved);
    }

    /**
     * Collections Head approves a settlement. Enforces separation of duties: the
     * approver's staff id must differ from {@code proposedBy}.
     *
     * @throws BusinessException {@code SOD_VIOLATION} if the approver also proposed it
     */
    @Transactional
    public SettlementView approve(UUID settlementId) {
        // Only a Collection Head (or ADMIN) approves — in addition to the proposer≠approver SoD below.
        requireOneOf(HEAD_ROLES);
        Settlement s = settlementRepository.findById(settlementId)
                .orElseThrow(() -> new ResourceNotFoundException("Settlement", String.valueOf(settlementId)));
        requirePending(s);
        collectionsService.assertMayApprove(s.getCollectionCaseId()); // the stage's Head; ADMIN only on recovery loans
        long approver = actorStaffId();
        Long proposedBy = s.getProposedBy();
        if (proposedBy != null && proposedBy == approver) {
            throw new BusinessException("SOD_VIOLATION",
                    "The approver must differ from the proposer (separation of duties)");
        }
        s.setStatus(SettlementStatus.APPROVED);
        s.setApprovedBy(approver);
        s.setApprovedAt(Instant.now());
        Settlement saved = settlementRepository.save(s);
        Long loanId = caseRepository.findById(saved.getCollectionCaseId())
                .map(CollectionCase::getLoanId).orElse(null);
        trail(com.navix.collections.entity.CollectionStageEvent.SETTLEMENT_APPROVED, saved);
        // The settlement caps what is owed from now on; if the borrower has already paid that much the
        // loan closes here, in the approval's own transaction, attributed to the approving Head.
        if (loanId != null) {
            loanDirectory.recomputeOutstanding(loanId);
        }
        publishSettlement(saved, loanId, true);
        return toView(saved);
    }

    /**
     * Collections Head rejects a proposed settlement. Enforces the same maker-checker rules as
     * {@link #approve}: only the Head (or ADMIN) may act, and the rejecter must differ from the
     * proposer. A rejected settlement is terminal and never caps the borrower's payable.
     *
     * @throws BusinessException {@code SETTLEMENT_NOT_PENDING} if already decided, or
     *                           {@code SOD_VIOLATION} if the rejecter also proposed it
     */
    @Transactional
    public SettlementView reject(UUID settlementId) {
        requireOneOf(HEAD_ROLES);
        Settlement s = settlementRepository.findById(settlementId)
                .orElseThrow(() -> new ResourceNotFoundException("Settlement", String.valueOf(settlementId)));
        requirePending(s);
        collectionsService.assertMayApprove(s.getCollectionCaseId());
        long rejecter = actorStaffId();
        Long proposedBy = s.getProposedBy();
        if (proposedBy != null && proposedBy == rejecter) {
            throw new BusinessException("SOD_VIOLATION",
                    "The approver must differ from the proposer (separation of duties)");
        }
        s.setStatus(SettlementStatus.REJECTED);
        s.setRejectedBy(rejecter);
        s.setRejectedAt(Instant.now());
        Settlement saved = settlementRepository.save(s);
        Long loanId = caseRepository.findById(saved.getCollectionCaseId())
                .map(CollectionCase::getLoanId).orElse(null);
        trail(com.navix.collections.entity.CollectionStageEvent.SETTLEMENT_REJECTED, saved);
        Long customerId = loanId == null ? null
                : loanDirectory.findLoan(loanId).map(LoanSummary::customerId).orElse(null);
        eventPublisher.publishEvent(new SettlementRejectedEvent(
                saved.getId(), saved.getCollectionCaseId(), loanId, customerId,
                saved.getSettlementAmount(), saved.getProposedBy(), Instant.now()));
        return toView(saved);
    }

    // ---- settle at the amount already paid -------------------------------------------------------

    /** Loan statuses a settle-at-paid can close (an application in ACTIVE/OVERDUE behind them). */
    private static final Set<String> LIVE_LOAN_STATUSES = Set.of("ACTIVE", "OVERDUE", "IN_COLLECTIONS");

    /** The loan, its live balance and what was paid, plus the first reason settle-at-paid is refused. */
    private record SettleAtPaidCheck(CollectionCase kase, LoanSummary loan, long paid, long outstanding,
                                     long grossDue, String blockCode, String blockMessage) {
        boolean eligible() {
            return blockCode == null;
        }
    }

    /**
     * What {@link #settleAtPaid} would do on this case, for the confirmation dialog. Same role and
     * stage guards as the action itself (Collection Head or ADMIN, either stage); a case the action cannot close comes back with
     * {@code eligible=false} and the reason rather than an error, so the screen can say why.
     */
    @Transactional(readOnly = true)
    public com.navix.collections.dto.CollectionsDtos.SettleAtPaidPreview previewSettleAtPaid(UUID caseId) {
        requireOneOf(HEAD_ROLES);
        collectionsService.assertCaseActionable(caseId);
        SettleAtPaidCheck c = checkSettleAtPaid(caseId);
        return new com.navix.collections.dto.CollectionsDtos.SettleAtPaidPreview(caseId, c.kase().getLoanId(),
                c.paid(), c.outstanding(), c.grossDue(), c.eligible(), c.blockCode(), c.blockMessage(),
                settlementRepository.findByCollectionCaseId(caseId).stream()
                        .filter(s -> s.getStatus() == SettlementStatus.PROPOSED)
                        .sorted(java.util.Comparator.comparing(Settlement::getCreatedAt,
                                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                        .map(this::toView)
                        .toList());
    }

    /**
     * Close a live loan by settlement at exactly what the borrower has already paid: the verified
     * payments become the full-and-final figure and the rest of today's balance is waived. With
     * nothing paid this is the "Direct close": a ₹0 settlement that waives the whole balance.
     * One confirmed step by the Collection Head or ADMIN, on a Collection- or Recovery-stage case
     * (the one money decision the Collection Head keeps on a Recovery case); any pending proposal
     * on the case is rejected first —
     * the settlement is recorded APPROVED with the decider as both proposer and approver, which is
     * the deliberate exception to the propose → approve maker-checker: no money changes hands, the
     * decision is a write-off of the remainder, and it is reserved to the people who approve
     * settlements anyway. The reason is mandatory and lands on the case trail.
     *
     * <p>The loan then closes through the ordinary settlement path ({@code recomputeOutstanding} →
     * {@code closeForLoanBySettlement}, audit action {@code SETTLED}), so the borrower gets the
     * LOAN_CLOSED message, the Settlement Letter and Settlement Closure Letter are available at once,
     * and the closure letter goes out on the auto-NOC schedule. No SETTLEMENT_APPROVED message is
     * sent — its copy asks the borrower to pay, and here there is nothing left to pay.
     *
     * @throws BusinessException {@code NOTHING_OUTSTANDING}, {@code LOAN_NOT_LIVE},
     *                           {@code MONEY_IN_FLIGHT}, {@code NOTE_REQUIRED}
     */
    @Transactional
    public SettlementView settleAtPaid(UUID caseId, String note) {
        requireOneOf(HEAD_ROLES);
        collectionsService.assertCaseActionable(caseId);
        String reason = note == null ? "" : note.trim();
        if (reason.isEmpty()) {
            throw new BusinessException("NOTE_REQUIRED", "Give a reason for closing the loan at the amount paid");
        }
        if (reason.length() > 500) {
            reason = reason.substring(0, 500);
        }
        SettleAtPaidCheck c = checkSettleAtPaid(caseId);
        if (!c.eligible()) {
            throw new BusinessException(c.blockCode(), c.blockMessage());
        }
        long actor = actorStaffId();
        Instant now = Instant.now();
        // Pending proposals are superseded by this close: reject them (no SoD check — nothing is
        // approved, a proposal is only withdrawn) and note each on the case trail.
        for (Settlement pending : settlementRepository.findByCollectionCaseId(caseId)) {
            if (pending.getStatus() == SettlementStatus.PROPOSED) {
                pending.setStatus(SettlementStatus.REJECTED);
                pending.setRejectedBy(actor);
                pending.setRejectedAt(now);
                trail(com.navix.collections.entity.CollectionStageEvent.SETTLEMENT_REJECTED,
                        settlementRepository.save(pending));
            }
        }
        Settlement s = new Settlement();
        s.setCollectionCaseId(caseId);
        s.setSettlementAmount(c.paid());
        s.setProposedBy(actor);
        s.setStatus(SettlementStatus.APPROVED);
        s.setApprovedBy(actor);
        s.setApprovedAt(now);
        s.setCreatedAt(now);
        Settlement saved = settlementRepository.save(s);
        collectionsService.recordCaseEvent(c.kase(), com.navix.collections.entity.CollectionStageEvent.SETTLEMENT_APPROVED,
                String.format("Settled at amount paid %s; balance %s waived. %s",
                        rupees(c.paid()), rupees(c.outstanding()), reason), null, null);
        Long loanId = c.kase().getLoanId();
        // The settlement now equals what was paid, so the balance is 0 as of the last payment and the
        // loan (and its application) close here, in this transaction.
        loanDirectory.recomputeOutstanding(loanId);
        String status = loanDirectory.findLoan(loanId).map(LoanSummary::status).orElse(null);
        if (!"CLOSED".equals(status)) {
            throw new BusinessException("SETTLEMENT_NOT_CLOSED",
                    "The loan did not close at the amount paid; nothing was changed");
        }
        return toView(saved);
    }

    private SettleAtPaidCheck checkSettleAtPaid(UUID caseId) {
        CollectionCase kase = caseRepository.findById(caseId)
                .orElseThrow(() -> new ResourceNotFoundException("CollectionCase", String.valueOf(caseId)));
        Long loanId = kase.getLoanId();
        LoanSummary loan = loanId == null ? null : loanDirectory.findLoan(loanId).orElse(null);
        if (loan == null) {
            throw new ResourceNotFoundException("Loan", String.valueOf(loanId));
        }
        LoanDues dues = loanDirectory.findDues(List.of(loanId)).get(loanId);
        long paid = dues == null ? 0L : dues.paidPaise();
        long grossDue = dues == null ? 0L : dues.grossDuePaise();
        long outstanding = loan.outstandingPaise() == null ? 0L : loan.outstandingPaise();
        String code = null;
        String message = null;
        if (loan.status() == null || !LIVE_LOAN_STATUSES.contains(loan.status())) {
            code = "LOAN_NOT_LIVE";
            message = "Only an active or overdue loan can be closed at the amount paid";
        } else if (outstanding <= 0L) {
            code = "NOTHING_OUTSTANDING";
            message = "Nothing is outstanding on this loan";
        } else {
            var inFlight = loanDirectory.unresolvedMoney(loanId);
            if (inFlight.isPresent()) {
                code = "MONEY_IN_FLIGHT";
                message = inFlight.get() + " — settle once it is resolved, so the amount paid is final";
            }
        }
        return new SettleAtPaidCheck(kase, loan, paid, outstanding, grossDue, code, message);
    }

    private static String rupees(long paise) {
        return String.format("Rs.%d.%02d", paise / 100, paise % 100);
    }

    /** Case-trail row (V112) for a settlement action, written in the action's own transaction. */
    private void trail(String action, Settlement s) {
        String note = String.format("Settlement Rs.%d.%02d", s.getSettlementAmount() / 100, s.getSettlementAmount() % 100);
        caseRepository.findById(s.getCollectionCaseId())
                .ifPresent(c -> collectionsService.recordCaseEvent(c, action, note, null, null));
    }

    /** Guard: only a PROPOSED settlement can be approved or rejected. */
    private static void requirePending(Settlement s) {
        if (s.getStatus() != SettlementStatus.PROPOSED) {
            throw new BusinessException("SETTLEMENT_NOT_PENDING",
                    "This settlement has already been " + s.getStatus().name().toLowerCase());
        }
    }

    /** Publish the proposed/approved settlement event, resolving the borrower via the loan. */
    private void publishSettlement(Settlement s, Long loanId, boolean approved) {
        Long customerId = loanId == null ? null
                : loanDirectory.findLoan(loanId).map(LoanSummary::customerId).orElse(null);
        if (approved) {
            eventPublisher.publishEvent(new SettlementApprovedEvent(
                    s.getId(), s.getCollectionCaseId(), loanId, customerId,
                    s.getSettlementAmount(), s.getApprovedBy(), Instant.now()));
        } else {
            eventPublisher.publishEvent(new SettlementProposedEvent(
                    s.getId(), s.getCollectionCaseId(), loanId, customerId,
                    s.getSettlementAmount(), s.getProposedBy(), Instant.now()));
        }
    }

    /** One settlement by id. Staff-only, same guard as {@link #listAll()}. */
    @Transactional(readOnly = true)
    public Settlement getSettlement(UUID settlementId) {
        requireNonDsaStaff();
        return settlementRepository.findById(settlementId)
                .orElseThrow(() -> new ResourceNotFoundException("Settlement", String.valueOf(settlementId)));
    }

    /**
     * All settlements (pending + approved), for the collections settlements worklist.
     *
     * <p>One {@link StaffDirectory#namesFor} batches every proposer/approver/rejecter name for the
     * whole page, rather than the up-to-three {@code findStaff} calls per row the single-row
     * {@link #toView(Settlement)} costs.
     *
     * <p>Guarded by {@link #requireNonDsaStaff()}: this read carried no authorization at all, so
     * any staff bearer — a DSA included — could list every settlement ever proposed.
     *
     * <p>Then narrowed to the collections roles (and ADMIN): each row now carries the borrower's
     * full PAN, bank account, email and bureau score, and a Telecaller, Accountant or credit role
     * calling the endpoint directly would otherwise read them for every settled borrower — wider
     * than their own customer scope. Those roles have no settlements screen to lose.
     */
    @Transactional(readOnly = true)
    public List<SettlementView> listAll() {
        requireNonDsaStaff();
        requireOneOf(DESK_ROLES);
        Set<UUID> scoped = collectionsService.scopedCaseIdsOrNull();
        List<Settlement> settlements = settlementRepository.findAll(org.springframework.data.domain.Sort.by(
                org.springframework.data.domain.Sort.Direction.DESC, "createdAt")).stream()
                .filter(s -> scoped == null || scoped.contains(s.getCollectionCaseId())).toList();
        Set<Long> staffIds = new HashSet<>();
        for (Settlement s : settlements) {
            staffIds.add(s.getProposedBy());
            staffIds.add(s.getApprovedBy());
            staffIds.add(s.getRejectedBy());
        }
        staffIds.removeIf(Objects::isNull);
        // Borrower + loan + dues behind each case, batched: one case read, one loan read and one
        // dues read for the whole page.
        Set<UUID> caseIds = new HashSet<>();
        settlements.forEach(s -> caseIds.add(s.getCollectionCaseId()));
        Map<UUID, CollectionCase> cases = new HashMap<>();
        Set<Long> loanIds = new HashSet<>();
        for (CollectionCase c : caseRepository.findAllById(caseIds)) {
            cases.put(c.getId(), c);
            if (c.getLoanId() != null) {
                loanIds.add(c.getLoanId());
            }
            if (c.getAssignedOfficerId() != null) {
                staffIds.add(c.getAssignedOfficerId());
            }
            if (c.getRecoveryOfficerId() != null) {
                staffIds.add(c.getRecoveryOfficerId());
            }
        }
        Map<Long, String> names = staffDirectory.namesFor(staffIds);
        Map<Long, LoanSummary> loans = loanIds.isEmpty() ? Map.of() : loanDirectory.findLoans(loanIds);
        Map<Long, LoanDues> dues = loanIds.isEmpty() ? Map.of() : loanDirectory.findDues(loanIds);
        com.navix.common.collections.CollectionStage pinned = collectionsService.pinnedStageOrNull();
        // The external recovery agency sees settlements on LIVE loans only: a closed loan's customer is
        // outside its book (each row carries PAN, bank account and bureau score).
        boolean agency = collectionsService.callerIsRecoveryAgency();
        return settlements.stream().map(s -> toView(s, names, cases, loans, dues))
                .filter(v -> pinned == null || v.stage() == pinned)
                .filter(v -> !agency || isLive(v.loanStatus()))
                .toList();
    }

    private SettlementView toView(Settlement s) {
        CollectionCase c = caseRepository.findById(s.getCollectionCaseId()).orElse(null);
        Long loanId = c == null ? null : c.getLoanId();
        LoanSummary loan = loanId == null ? null : loanDirectory.findLoan(loanId).orElse(null);
        LoanDues dues = loanId == null ? null : loanDirectory.findDues(List.of(loanId)).get(loanId);
        return view(s, staffName(s.getProposedBy()), staffName(s.getApprovedBy()),
                staffName(s.getRejectedBy()), c == null ? null : staffName(c.stageOwner()),
                loanId, loan, dues, stageOf(c));
    }

    /** Batched variant of {@link #toView(Settlement)} for {@link #listAll()} — reads pre-resolved
     *  names, cases, loans and dues instead of resolving them per row. */
    private SettlementView toView(Settlement s, Map<Long, String> names, Map<UUID, CollectionCase> cases,
                                  Map<Long, LoanSummary> loans, Map<Long, LoanDues> dues) {
        CollectionCase c = cases.get(s.getCollectionCaseId());
        Long loanId = c == null ? null : c.getLoanId();
        Long officer = c == null ? null : c.stageOwner();
        return view(s,
                s.getProposedBy() == null ? null : names.get(s.getProposedBy()),
                s.getApprovedBy() == null ? null : names.get(s.getApprovedBy()),
                s.getRejectedBy() == null ? null : names.get(s.getRejectedBy()),
                officer == null ? null : names.get(officer),
                loanId, loanId == null ? null : loans.get(loanId), loanId == null ? null : dues.get(loanId),
                stageOf(c));
    }

    private static boolean isLive(String loanStatus) {
        return loanStatus != null && java.util.Set.of("ACTIVE", "OVERDUE", "IN_COLLECTIONS").contains(loanStatus);
    }

    /** The case's stage (Recovery once the Collection Head sent it there); no case = Collection. */
    private static com.navix.common.collections.CollectionStage stageOf(CollectionCase c) {
        return c == null ? com.navix.common.collections.CollectionStage.COLLECTION : c.stage();
    }

    private static SettlementView view(Settlement s, String proposedByName, String approvedByName,
                                       String rejectedByName, String officerName, Long loanId,
                                       LoanSummary loan, LoanDues d,
                                       com.navix.common.collections.CollectionStage stage) {
        SettlementStatus status = s.getStatus() != null ? s.getStatus() : SettlementStatus.PROPOSED;
        int dpd = loan == null || loan.dueDate() == null ? 0
                : DPD.daysPastDue(loan.dueDate(), LocalDate.now(IST));
        return new SettlementView(
                s.getId(), s.getCollectionCaseId(), s.getSettlementAmount(),
                s.getProposedBy(), proposedByName,
                s.getApprovedBy(), approvedByName,
                s.getRejectedBy(), rejectedByName,
                status.name(),
                s.getCreatedAt(), s.getApprovedAt(), s.getRejectedAt(),
                loanId,
                loan == null ? null : loan.customerId(),
                loan == null ? null : loan.borrowerName(),
                loan == null ? null : loan.mobile(),
                loan == null ? null : loan.status(),
                loan == null ? null : loan.principalPaise(),
                loan == null ? null : loan.outstandingPaise(),
                loan == null ? null : loan.dueDate(),
                dpd, DPD.bucket(dpd),
                loan == null ? null : loan.pan(),
                d == null ? null : d.email(),
                loan == null ? null : loan.employer(),
                loan == null ? null : loan.employmentStatus(),
                loan == null ? null : loan.monthlySalaryPaise(),
                loan == null ? null : loan.salaryBank(),
                d == null ? null : d.accountNumber(),
                d == null ? null : d.ifsc(),
                d == null ? null : d.bureauScore(),
                officerName,
                loan == null ? null : loan.disbursedOn(),
                loan == null ? null : loan.netDisbursedPaise(),
                d == null ? null : d.interestPaise(),
                d == null ? null : d.interestDays(),
                d == null ? null : d.penaltyPaise(),
                d == null ? null : d.penaltyDays(),
                d == null ? null : d.paidPaise(),
                d == null ? null : d.grossDuePaise(),
                stage);
    }

    private String staffName(Long staffId) {
        if (staffId == null) {
            return null;
        }
        return staffDirectory.findStaff(staffId).map(StaffSummary::name).orElse(null);
    }
}
