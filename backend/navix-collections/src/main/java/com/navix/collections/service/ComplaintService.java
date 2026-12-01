package com.navix.collections.service;

import com.navix.collections.dto.ComplaintDtos.BorrowerComplaintView;
import com.navix.collections.dto.ComplaintDtos.StaffComplaintPage;
import com.navix.collections.dto.ComplaintDtos.StaffComplaintView;
import com.navix.collections.entity.CollectionCase;
import com.navix.collections.entity.CollectionStageEvent;
import com.navix.collections.entity.Complaint;
import com.navix.collections.repository.CollectionCaseRepository;
import com.navix.collections.repository.ComplaintRepository;
import com.navix.common.collections.CollectionStage;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The complaint register. A borrower raises and reads their own (customer id ONLY from the JWT); the
 * collections desk and recovery agency log and read them on cases they can reach; ADMIN and the Collection
 * Head also assign and resolve. A HARASSMENT_CONDUCT complaint can never be resolved by the staffer it
 * names (SoD). Each create / status change lands on the case trail when the loan has a case.
 */
@Service
@RequiredArgsConstructor
public class ComplaintService {

    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final int MAX_PER_DAY = 5;
    static final int SLA_DAYS = 30;
    static final int COMPLAINT_LOCK = 7102;
    private static final Set<String> MANAGERS = Set.of("ADMIN", "COLLECTION_HEAD");
    private static final Map<String, Set<String>> NEXT = Map.of(
            Complaint.OPEN, Set.of(Complaint.IN_PROGRESS, Complaint.RESOLVED),
            Complaint.IN_PROGRESS, Set.of(Complaint.RESOLVED),
            Complaint.RESOLVED, Set.of(Complaint.CLOSED, Complaint.IN_PROGRESS),
            Complaint.CLOSED, Set.of());

    private final ComplaintRepository complaints;
    private final CollectionCaseRepository caseRepository;
    private final CollectionsService collectionsService;
    private final LoanDirectory loanDirectory;
    private final StaffDirectory staffDirectory;
    private final ApplicationEventPublisher eventPublisher;
    private final com.navix.collections.repository.CollectionStageEventRepository stageEvents;

    private Clock clock = Clock.system(IST);

    void setClock(Clock clock) {
        this.clock = clock;
    }

    // ---- borrower ---------------------------------------------------------------------------

    @Transactional
    public BorrowerComplaintView raiseAsBorrower(String category, Long loanId, String description) {
        Long customerId = borrowerId();
        String cat = validCategory(category);
        String text = validDescription(description);
        if (loanId != null) {
            ownLoan(customerId, loanId);
        }
        stageEvents.lockDailyCap(COMPLAINT_LOCK, customerId.toString()); // serialise the daily cap
        Instant dayStart = LocalDate.now(clock).atStartOfDay(IST).toInstant();
        if (complaints.countByCustomerIdAndSourceAndCreatedAtGreaterThanEqual(
                customerId, Complaint.BORROWER, dayStart) >= MAX_PER_DAY) {
            throw new BusinessException("TOO_MANY_COMPLAINTS", "You can raise at most 5 complaints a day");
        }
        Complaint c = persist(Complaint.BORROWER, customerId, loanId, cat, text, null, null);
        return BorrowerComplaintView.of(c);
    }

    @Transactional(readOnly = true)
    public List<BorrowerComplaintView> listMine() {
        return complaints.findByCustomerIdAndSourceOrderByCreatedAtDesc(borrowerId(), Complaint.BORROWER)
                .stream().map(BorrowerComplaintView::of).toList();
    }

    // ---- staff ------------------------------------------------------------------------------

    @Transactional
    public StaffComplaintView create(Long customerId, Long loanId, String category, String description,
                                     Long againstStaffId) {
        String role = requireStaff();
        String cat = validCategory(category);
        String text = validDescription(description);
        if (againstStaffId != null) {
            if (!Complaint.HARASSMENT_CONDUCT.equals(cat)) {
                throw new BusinessException("INVALID_COMPLAINT", "A staff member can only be named in a conduct complaint");
            }
            if (staffDirectory.findStaff(againstStaffId).isEmpty()) {
                throw new ResourceNotFoundException("Staff", String.valueOf(againstStaffId));
            }
        }
        if (loanId != null) {
            ownLoan(customerId, loanId);
        }
        if (!MANAGERS.contains(role)) {
            // Desk and agency: only on a case they can reach (CASE_NOT_ASSIGNED / not found outside their book).
            Optional<CollectionCase> c = loanId == null ? Optional.empty()
                    : caseRepository.findFirstByLoanIdOrderByCreatedAtDesc(loanId);
            if (c.isEmpty()) {
                throw new BusinessException("CASE_REQUIRED", "Log the complaint on a loan that has a collections case");
            }
            collectionsService.assertCaseAccessible(c.get().getId());
        }
        return view(persist(Complaint.STAFF, customerId, loanId, cat, text, againstStaffId, staffId()));
    }

    @Transactional(readOnly = true)
    public StaffComplaintPage list(String status, String category, Long customerId, int page, int size) {
        String role = requireStaff();
        if (status != null && !Complaint.STATUSES.contains(status)) {
            throw new BusinessException("INVALID_COMPLAINT", "Unknown status");
        }
        if (category != null && !Complaint.CATEGORIES.contains(category)) {
            throw new BusinessException("INVALID_COMPLAINT", "Unknown category");
        }
        boolean scoped = !MANAGERS.contains(role);
        List<Long> loanIds = scoped ? reachableLoanIds(role) : List.of(-1L);
        int sz = Math.max(1, Math.min(size, 100));
        int pg = Math.max(0, page);
        if (scoped && loanIds.isEmpty()) {
            return new StaffComplaintPage(List.of(), pg, sz, 0);
        }
        Page<Complaint> p = complaints.search(status, category, customerId, scoped, loanIds,
                PageRequest.of(pg, sz, Sort.by(Sort.Direction.DESC, "createdAt")));
        return new StaffComplaintPage(p.getContent().stream().map(this::view).toList(), pg, sz, p.getTotalElements());
    }

    @Transactional
    public StaffComplaintView assign(Long id, Long assigneeId) {
        requireManager();
        Complaint c = load(id);
        StaffSummary s = staffDirectory.findStaff(assigneeId)
                .orElseThrow(() -> new ResourceNotFoundException("Staff", String.valueOf(assigneeId)));
        if (!s.active()) {
            throw new BusinessException("INVALID_ASSIGNEE", "The assignee is not an active staff member");
        }
        if (Complaint.HARASSMENT_CONDUCT.equals(c.getCategory()) && assigneeId.equals(c.getAgainstStaffId())) {
            throw new BusinessException("SOD_VIOLATION", "A complaint cannot be assigned to the staff member it names");
        }
        if (Complaint.CLOSED.equals(c.getStatus())) {
            throw new BusinessException("ILLEGAL_TRANSITION", "The complaint is closed");
        }
        c.setAssignedTo(assigneeId);
        if (Complaint.OPEN.equals(c.getStatus())) {
            c.setStatus(Complaint.IN_PROGRESS);
        }
        touch(c);
        trail(c, "Assigned to " + s.name());
        return view(c);
    }

    @Transactional
    public StaffComplaintView updateStatus(Long id, String status, String resolution) {
        requireManager();
        Complaint c = load(id);
        if (status == null || !Complaint.STATUSES.contains(status)) {
            throw new BusinessException("INVALID_COMPLAINT", "Unknown status");
        }
        if (!NEXT.getOrDefault(c.getStatus(), Set.of()).contains(status)) {
            throw new BusinessException("ILLEGAL_TRANSITION", c.getStatus() + " -> " + status + " is not allowed");
        }
        boolean closing = Complaint.RESOLVED.equals(status) || Complaint.CLOSED.equals(status);
        if (closing && Complaint.HARASSMENT_CONDUCT.equals(c.getCategory())) {
            requireNotConflicted(c);
        }
        if (Complaint.RESOLVED.equals(status)) {
            String r = resolution == null ? "" : resolution.trim();
            if (r.length() < 5 || r.length() > 2000) {
                throw new BusinessException("INVALID_RESOLUTION", "Resolution must be 5 to 2000 characters");
            }
            c.setResolution(r);
            c.setResolvedAt(clock.instant());
            c.setResolvedBy(staffId());
        }
        c.setStatus(status);
        touch(c);
        trail(c, "Status " + status);
        return view(c);
    }

    // ---- internals --------------------------------------------------------------------------

    private Complaint persist(String source, Long customerId, Long loanId, String category, String text,
                              Long againstStaffId, Long raisedBy) {
        Instant now = clock.instant();
        Complaint c = new Complaint();
        c.setTicketNo("TMP-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24)); // fits varchar(32)
        c.setSource(source);
        c.setCustomerId(customerId);
        c.setLoanId(loanId);
        c.setCategory(category);
        c.setDescription(text);
        c.setAgainstStaffId(againstStaffId);
        c.setRaisedBy(raisedBy);
        c.setSlaDueAt(now.plus(SLA_DAYS, ChronoUnit.DAYS));
        c.setCreatedAt(now);
        c.setUpdatedAt(now);
        c = complaints.save(c);
        c.setTicketNo("DBC-" + DateTimeFormatter.ofPattern("yyyyMM").format(now.atZone(IST)) + "-" + c.getId());
        complaints.save(c);
        trail(c, null, CollectionStageEvent.COMPLAINT_RAISED);
        eventPublisher.publishEvent(new ComplaintRaisedEvent(c.getId(), c.getTicketNo(), customerId, loanId,
                category.replace('_', ' ').toLowerCase()));
        return c;
    }

    private void trail(Complaint c, String note) {
        trail(c, note, CollectionStageEvent.COMPLAINT_UPDATED);
    }

    private void trail(Complaint c, String note, String action) {
        if (c.getLoanId() == null) return;
        caseRepository.findFirstByLoanIdOrderByCreatedAtDesc(c.getLoanId()).ifPresent(cc ->
                collectionsService.recordCaseEvent(cc, action,
                        c.getTicketNo() + (note == null ? "" : " - " + note), null, null));
    }

    private void touch(Complaint c) {
        c.setUpdatedAt(clock.instant());
        complaints.save(c);
    }

    /** The resolver may be neither the named staffer nor, when none is named, the case's own officers. */
    private void requireNotConflicted(Complaint c) {
        Long me = staffId();
        Set<Long> conflicted = new HashSet<>();
        if (c.getAgainstStaffId() != null) {
            conflicted.add(c.getAgainstStaffId());
        } else if (c.getLoanId() != null) {
            caseRepository.findFirstByLoanIdOrderByCreatedAtDesc(c.getLoanId()).ifPresent(cc -> {
                if (cc.getAssignedOfficerId() != null) conflicted.add(cc.getAssignedOfficerId());
                if (cc.getRecoveryOfficerId() != null) conflicted.add(cc.getRecoveryOfficerId());
            });
        }
        if (me != null && conflicted.contains(me)) {
            throw new BusinessException("SOD_VIOLATION", "You cannot resolve a conduct complaint that concerns you");
        }
    }

    /** Loans the non-manager may see complaints on: the recovery book (agency head) or their own cases. */
    private List<Long> reachableLoanIds(String role) {
        if ("RECOVERY_HEAD".equals(role)) {
            return caseRepository.recoveryBookLoanIds();
        }
        if ("RECOVERY_EXECUTIVE".equals(role)) {
            // The agency's reach is the LIVE recovery book only: a closed loan drops out, like everywhere else.
            Long me = staffIdOrNull();
            return me == null ? List.of() : caseRepository.recoveryBookLoanIdsFor(me);
        }
        Set<UUID> ids = collectionsService.scopedCaseIdsOrNull();
        if (ids == null || ids.isEmpty()) return List.of();
        return caseRepository.findAllById(ids).stream().map(CollectionCase::getLoanId)
                .filter(java.util.Objects::nonNull).toList();
    }

    private static Long staffIdOrNull() {
        CurrentActor a = ActorContext.get();
        if (a == null || a.id() == null) return null;
        try {
            return Long.valueOf(a.id());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void ownLoan(Long customerId, Long loanId) {
        LoanSummary loan = loanDirectory.findLoan(loanId).orElse(null);
        if (loan == null || loan.customerId() == null || !loan.customerId().equals(customerId)) {
            throw new ResourceNotFoundException("Loan", String.valueOf(loanId));
        }
    }

    private Complaint load(Long id) {
        return complaints.findById(id).orElseThrow(() -> new ResourceNotFoundException("Complaint", String.valueOf(id)));
    }

    private StaffComplaintView view(Complaint c) {
        String assignee = c.getAssignedTo() == null ? null
                : staffDirectory.findStaff(c.getAssignedTo()).map(StaffSummary::name).orElse(null);
        return new StaffComplaintView(c.getId(), c.getTicketNo(), c.getCustomerId(), c.getLoanId(), c.getSource(),
                c.getCategory(), c.getDescription(), c.getAgainstStaffId(), c.getStatus(), c.getRaisedBy(),
                c.getAssignedTo(), assignee, c.getResolution(), c.getSlaDueAt(), c.getResolvedAt(),
                c.getResolvedBy(), c.getCreatedAt(), c.getUpdatedAt());
    }

    private static String validCategory(String category) {
        String cat = category == null ? "" : category.trim().toUpperCase();
        if (!Complaint.CATEGORIES.contains(cat)) {
            throw new BusinessException("INVALID_COMPLAINT", "Unknown complaint category");
        }
        return cat;
    }

    private static String validDescription(String description) {
        String t = description == null ? "" : description.trim();
        if (t.length() < 10 || t.length() > 2000) {
            throw new BusinessException("INVALID_COMPLAINT", "Describe the complaint in 10 to 2000 characters");
        }
        return t;
    }

    private static Long borrowerId() {
        CurrentActor a = ActorContext.get();
        if (a == null || !"BORROWER".equals(a.role())) {
            throw new BusinessException("FORBIDDEN_ROLE", "Borrower action required");
        }
        try {
            return Long.valueOf(a.id());
        } catch (NumberFormatException e) {
            throw new BusinessException("FORBIDDEN_ROLE", "Borrower action required");
        }
    }

    /** Desk roles + ADMIN only; DSA, accountants, credit etc. are refused by omission. */
    private static String requireStaff() {
        CurrentActor a = ActorContext.get();
        String role = a == null ? null : a.role();
        if (role == null || (!CollectionStage.DESK_ROLES.contains(role) && !"ADMIN".equals(role))) {
            throw new BusinessException("FORBIDDEN_ROLE",
                    "This action requires a Collection or Recovery role, or ADMIN");
        }
        return role;
    }

    private static void requireManager() {
        if (!MANAGERS.contains(requireStaff())) {
            throw new BusinessException("FORBIDDEN_ROLE", "This action requires role COLLECTION_HEAD or ADMIN");
        }
    }

    private static Long staffId() {
        try {
            return Long.valueOf(ActorContext.get().id());
        } catch (RuntimeException e) {
            return null;
        }
    }
}
