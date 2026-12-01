package com.navix.app.dashboard;

import com.navix.common.collections.CollectionStage;
import com.navix.common.staff.StaffDirectory;
import com.navix.common.staff.StaffSummary;
import com.navix.loan.entity.Loan;
import com.navix.loan.repository.LoanRepository;
import com.navix.loan.service.RepaymentService;
import com.navix.loan.service.RepaymentService.OutstandingBreakdown;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The Recovery dashboard: every case the Collection Head has <b>sent to Recovery</b> ({@link
 * CollectionStage#RECOVERY}, {@code collection_case.sent_to_recovery_at}, V111 — only loans more than 6 days
 * past due may be sent). One page answers, in order: how big is the recovery book and who holds it, what
 * came in this period, where the book sits by age, how many due loans Collections cured before handing
 * over, and which cases need a human today.
 *
 * <p>Views: ADMIN (whole book, or the staff it is narrowed to), RECOVERY_HEAD (whole book — the Head
 * owns the unallocated queue too), COLLECTION_HEAD (whole book, read-only — it sent these cases) and
 * RECOVERY_EXECUTIVE (only the cases the officer holds).
 *
 * <p>Conventions shared with the rest of the dashboard: money is integer paise; "outstanding" is the
 * compute-on-read balance ({@link RepaymentService}), never the cached {@code loan.outstanding}; money
 * recovered is {@code payment.status = 'VERIFIED'} only (never {@code collection_payment}, which would
 * count the same rupee twice). A payment counts as RECOVERED when it was received on or after the day its
 * case was sent to Recovery; a closure counts when the loan closed while its case was in Recovery.
 */
@Service
@RequiredArgsConstructor
public class RecoveryDashboardService {

    private static final int START = CollectionStage.RECOVERY_START_DPD;
    private static final int PRICING_CHUNK = 2000;
    private static final int ATTENTION_ROWS = 12;
    /** A recovery case nobody has logged an interaction on for this many days is flagged. */
    static final int STALE_CONTACT_DAYS = 7;

    private final MetricQueries metrics;
    private final StaffDirectory staffDirectory;
    private final RepaymentService repayments;
    private final LoanRepository loanRepository;

    // ---- response ---------------------------------------------------------------------------

    /**
     * @param recoveryStartDpd the first DPD on which a case may be sent to Recovery (7) — the UI prints it
     * @param scopeLabel       "Whole recovery book" / "Your recovery cases" / "Selected staff"
     */
    public record Recovery(int recoveryStartDpd, String asOf, String from, String to, String scopeLabel,
                           boolean teamView, Kpis kpis, List<Bucket> buckets, List<Day> trend, Funnel funnel,
                           List<Officer> officers, List<AttentionRow> attention) {
    }

    /** The headline cards. {@code prev*} are the same figure for the previous window of equal length. */
    public record Kpis(long bookCount, long bookPaise, long unallocatedCount, long unallocatedPaise,
                       long npaCount, long npaPaise, long recoveredPaise, long prevRecoveredPaise,
                       long recoveredLoans, long closedCount, long prevClosedCount, long enteredCount,
                       long prevEnteredCount, long ptpDueToday, long ptpBroken, long staleContact,
                       long pendingSettlements, long pendingPayments) {
    }

    /** One rung of the ageing ladder. {@code label} is display text ("8–30 days"). */
    public record Bucket(String key, String label, int minDpd, Integer maxDpd, long count, long outstandingPaise,
                         long unallocated) {
    }

    /** One day of the period: money recovered and cases sent to Recovery that day. */
    public record Day(String date, long recoveredPaise, long entered, long closed) {
    }

    /**
     * Loans that fell due in the period (and are already due), followed through the handover. Principal
     * in paise next to each count. {@code inCollections} are past due, open and NOT sent to Recovery.
     */
    public record Funnel(long due, long duePaise, long paidOnTime, long paidOnTimePaise, long curedInCollections,
                         long curedPaise, long inCollections, long inCollectionsPaise, long reachedRecovery,
                         long reachedPaise, long recoveredClosed, long recoveredClosedPaise, long stillInRecovery,
                         long stillPaise) {
    }

    /** One recovery officer's book and period. {@code staffId} null = the Unallocated row. */
    public record Officer(Long staffId, String name, String role, long openCases, long outstandingPaise,
                          long recoveredPaise, long closed, long interactions, long ptpDueToday, long ptpBroken,
                          long staleContact) {
    }

    /** A recovery case that needs someone now, with the reason in words. */
    public record AttentionRow(long loanId, Long customerId, String borrowerName, String mobile, int dpd,
                               long outstandingPaise, Long officerId, String officerName, String lastContactOn,
                               String reason) {
    }

    // ---- entry point ------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Recovery recovery(DashboardScope scope, LocalDate from, LocalDate to) {
        scope.require("ADMIN", "RECOVERY_HEAD", "RECOVERY_EXECUTIVE", "COLLECTION_HEAD");
        LocalDate today = DashboardService.today();
        boolean selfView = scope.viewIn("RECOVERY_EXECUTIVE");
        // Whose cases count: an executive view is its roster ([self] for a real executive); the Head sees
        // the whole book (the unallocated queue is theirs); ADMIN the whole book unless narrowed.
        Set<Long> officers;
        if (selfView) {
            officers = new HashSet<>(scope.staffIds());
        } else if (scope.viewIn("RECOVERY_HEAD", "COLLECTION_HEAD")) {
            officers = null;
        } else {
            officers = scope.allStaff() ? null : new HashSet<>(scope.staffIds());
        }
        boolean wholeBook = officers == null;
        String scopeLabel = selfView ? (scope.staffIds().size() == 1 ? "Your recovery cases" : "Recovery executives' cases")
                : wholeBook ? "Whole recovery book" : "Selected staff";

        List<BookRow> book = book(today, officers);
        Map<Long, Long> owed = price(book.stream().map(BookRow::loanId).toList(), today);
        Map<Long, PtpState> ptp = ptpStates(book, today);
        Map<Long, LocalDate> lastContact = lastContact(book);

        LocalDate[] prev = MetricQueries.previousWindow(from, to);
        Map<LocalDate, Long> recoveredByDay = recoveredByDay(from, to, officers);
        long prevRecovered = recoveredByDay(prev[0], prev[1], officers).values().stream().mapToLong(Long::longValue).sum();
        Map<LocalDate, Long> closedByDay = closedByDay(from, to, officers);
        long prevClosed = closedByDay(prev[0], prev[1], officers).values().stream().mapToLong(Long::longValue).sum();
        Map<LocalDate, Long> enteredByDay = selfView ? assignedByDay(from, to, officers) : enteredByDay(from, to, today);
        long prevEntered = (selfView ? assignedByDay(prev[0], prev[1], officers) : enteredByDay(prev[0], prev[1], today))
                .values().stream().mapToLong(Long::longValue).sum();

        long bookPaise = 0, unallocN = 0, unallocP = 0, npaN = 0, npaP = 0, due = 0, broken = 0, stale = 0;
        for (BookRow r : book) {
            long o = owed.getOrDefault(r.loanId(), 0L);
            bookPaise += o;
            if (r.officerId() == null) {
                unallocN++;
                unallocP += o;
            }
            if (r.dpd() > 90) {
                npaN++;
                npaP += o;
            }
            PtpState s = ptp.get(r.loanId());
            if (s == PtpState.DUE_TODAY) due++;
            if (s == PtpState.BROKEN) broken++;
            if (isStale(lastContact.get(r.loanId()), today)) stale++;
        }
        long[] pending = pendingApprovals(today, officers);
        long recovered = recoveredByDay.values().stream().mapToLong(Long::longValue).sum();
        Kpis kpis = new Kpis(book.size(), bookPaise, wholeBook ? unallocN : 0, wholeBook ? unallocP : 0, npaN, npaP,
                recovered, prevRecovered, recoveredLoans(from, to, officers),
                closedByDay.values().stream().mapToLong(Long::longValue).sum(), prevClosed,
                enteredByDay.values().stream().mapToLong(Long::longValue).sum(), prevEntered,
                due, broken, stale, pending[0], pending[1]);

        List<Day> trend = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            trend.add(new Day(d.toString(), recoveredByDay.getOrDefault(d, 0L), enteredByDay.getOrDefault(d, 0L),
                    closedByDay.getOrDefault(d, 0L)));
        }

        boolean teamView = !selfView;
        return new Recovery(START, today.toString(), from.toString(), to.toString(), scopeLabel, teamView, kpis,
                buckets(book, owed), trend,
                teamView ? funnel(from, to, today) : null,
                teamView ? officers(book, owed, ptp, lastContact, from, to, today, officers) : List.of(),
                attention(book, owed, ptp, lastContact, today));
    }

    // ---- the book (point in time) -----------------------------------------------------------

    /** A live loan whose case is in Recovery today, with its recovery officer (null = unallocated). */
    record BookRow(long loanId, Long customerId, String name, String mobile, int dpd, Long officerId,
                   String officerName) {
    }

    /** Latest case per loan, as everywhere else ({@code CollectionsWorklistQuery}). */
    private static final String LATEST_CASE = "(select distinct on (c.loan_id) c.id, c.loan_id, c.recovery_officer_id,"
            + " c.recovery_assigned_at, c.sent_to_recovery_at"
            + " from collection_case c order by c.loan_id, c.created_at desc, c.id) cc";

    /** IST day the latest case was sent to Recovery. */
    private static final String SENT_DAY = MetricSql.ist("cc.sent_to_recovery_at");

    private static final String LIVE = "l.status in ('ACTIVE', 'OVERDUE', 'IN_COLLECTIONS')";

    private List<BookRow> book(LocalDate today, Set<Long> officers) {
        MapSqlParameterSource p = officerParams(officers).addValue("today", today);
        String sql = "select l.id, l.customer_id, pr.full_name, pr.mobile,"
                + " greatest(0, cast(:today as date) - l.due_date) as dpd,"
                + " cc.recovery_officer_id, su.name as officer_name"
                + " from loan l"
                + " join " + LATEST_CASE + " on cc.loan_id = l.id"
                + " left join staff_user su on su.id = cc.recovery_officer_id"
                + " left join (select distinct on (a.loan_id) a.loan_id, a.id as app_id from loan_application a"
                + "   where a.loan_id is not null order by a.loan_id, a.id) la on la.loan_id = l.id"
                + " left join customer_profile pr on pr.application_id = la.app_id"
                + " where " + LIVE + " and l.due_date is not null and cc.sent_to_recovery_at is not null"
                + officerClause("cc.recovery_officer_id", officers)
                + " order by dpd desc, l.id";
        return metrics.jdbc().query(sql, p, (rs, i) -> {
            long officer = rs.getLong("recovery_officer_id");
            Long officerId = rs.wasNull() ? null : officer;
            long cust = rs.getLong("customer_id");
            return new BookRow(rs.getLong("id"), rs.wasNull() ? null : cust, rs.getString("full_name"),
                    rs.getString("mobile"), rs.getInt("dpd"), officerId, rs.getString("officer_name"));
        });
    }

    private static List<Bucket> buckets(List<BookRow> book, Map<Long, Long> owed) {
        Object[][] rungs = {{"D8_30", "Up to 30 days", 0, 30}, {"D31_60", "31–60 days", 31, 60},
                {"D61_90", "61–90 days", 61, 90}, {"D90_PLUS", "90+ days (NPA)", 91, null}};
        List<Bucket> out = new ArrayList<>();
        for (Object[] r : rungs) {
            int min = (Integer) r[2];
            Integer max = (Integer) r[3];
            long n = 0, paise = 0, unalloc = 0;
            for (BookRow b : book) {
                if (b.dpd() < min || (max != null && b.dpd() > max)) continue;
                n++;
                paise += owed.getOrDefault(b.loanId(), 0L);
                if (b.officerId() == null) unalloc++;
            }
            out.add(new Bucket((String) r[0], (String) r[1], min, max, n, paise, unalloc));
        }
        return out;
    }

    // ---- promises to pay and contact ---------------------------------------------------------

    enum PtpState { NONE, KEPT, PENDING, DUE_TODAY, BROKEN }

    /**
     * The state of each book loan's LATEST promise-to-pay: due today, broken (the date passed with no
     * verified payment since the promise was logged), kept, or still ahead.
     */
    private Map<Long, PtpState> ptpStates(List<BookRow> book, LocalDate today) {
        Map<Long, PtpState> out = new HashMap<>();
        if (book.isEmpty()) return out;
        MapSqlParameterSource p = new MapSqlParameterSource("loanIds", book.stream().map(BookRow::loanId).toList());
        String sql = "select c.loan_id, ptp.promise_to_pay_date as d,"
                + " exists (select 1 from payment pay where pay.loan_id = c.loan_id and pay.status = 'VERIFIED'"
                + "   and pay.paid_on >= " + MetricSql.ist("ptp.logged_at") + ") as paid"
                + " from (select distinct on (i.collection_case_id) i.collection_case_id, i.promise_to_pay_date, i.logged_at"
                + "   from interaction_log i where i.outcome = 'PROMISE_TO_PAY' and i.promise_to_pay_date is not null"
                + "   order by i.collection_case_id, i.logged_at desc) ptp"
                + " join collection_case c on c.id = ptp.collection_case_id"
                + " where c.loan_id in (:loanIds)";
        metrics.jdbc().query(sql, p, rs -> {
            LocalDate d = rs.getObject("d", LocalDate.class);
            boolean paid = rs.getBoolean("paid");
            PtpState s = paid ? PtpState.KEPT : d.isBefore(today) ? PtpState.BROKEN
                    : d.isEqual(today) ? PtpState.DUE_TODAY : PtpState.PENDING;
            out.merge(rs.getLong("loan_id"), s, (a, b) -> a.ordinal() >= b.ordinal() ? a : b);
        });
        return out;
    }

    /** IST day of the latest interaction logged on each book loan's case(s). */
    private Map<Long, LocalDate> lastContact(List<BookRow> book) {
        Map<Long, LocalDate> out = new HashMap<>();
        if (book.isEmpty()) return out;
        String sql = "select c.loan_id, max(" + MetricSql.ist("i.logged_at") + ") as d from interaction_log i"
                + " join collection_case c on c.id = i.collection_case_id where c.loan_id in (:loanIds) group by 1";
        metrics.jdbc().query(sql, new MapSqlParameterSource("loanIds", book.stream().map(BookRow::loanId).toList()),
                rs -> {
                    out.put(rs.getLong("loan_id"), rs.getObject("d", LocalDate.class));
                });
        return out;
    }

    private static boolean isStale(LocalDate last, LocalDate today) {
        return last == null || last.isBefore(today.minusDays(STALE_CONTACT_DAYS - 1L));
    }

    // ---- period flows -------------------------------------------------------------------------

    /** Verified money received on or after the day the loan's case was sent to Recovery, per payment day. */
    private Map<LocalDate, Long> recoveredByDay(LocalDate from, LocalDate to, Set<Long> officers) {
        Map<LocalDate, Long> out = new LinkedHashMap<>();
        String sql = "select p.paid_on as d, coalesce(sum(p.amount), 0) as amt from payment p"
                + " join loan l on l.id = p.loan_id"
                + " left join " + LATEST_CASE + " on cc.loan_id = l.id"
                + " where p.status = 'VERIFIED' and p.paid_on between :from and :to"
                + " and cc.sent_to_recovery_at is not null and p.paid_on >= " + SENT_DAY
                + officerClause("cc.recovery_officer_id", officers) + " group by 1";
        metrics.jdbc().query(sql, periodParams(from, to, officers), rs -> {
            out.put(rs.getObject("d", LocalDate.class), rs.getLong("amt"));
        });
        return out;
    }

    /** Distinct loans that paid anything while in Recovery in the window. */
    private long recoveredLoans(LocalDate from, LocalDate to, Set<Long> officers) {
        Long n = metrics.jdbc().queryForObject("select count(distinct p.loan_id) from payment p"
                + " join loan l on l.id = p.loan_id"
                + " left join " + LATEST_CASE + " on cc.loan_id = l.id"
                + " where p.status = 'VERIFIED' and p.paid_on between :from and :to"
                + " and cc.sent_to_recovery_at is not null and p.paid_on >= " + SENT_DAY
                + officerClause("cc.recovery_officer_id", officers), periodParams(from, to, officers), Long.class);
        return n == null ? 0 : n;
    }

    /** Loans that closed while their case was in Recovery, per closing day. */
    private Map<LocalDate, Long> closedByDay(LocalDate from, LocalDate to, Set<Long> officers) {
        Map<LocalDate, Long> out = new LinkedHashMap<>();
        String sql = "select l.closed_on as d, count(*) as n from loan l"
                + " left join " + LATEST_CASE + " on cc.loan_id = l.id"
                + " where l.status = 'CLOSED' and l.closed_on between :from and :to"
                + " and cc.sent_to_recovery_at is not null"
                + officerClause("cc.recovery_officer_id", officers) + " group by 1";
        metrics.jdbc().query(sql, periodParams(from, to, officers), rs -> {
            out.put(rs.getObject("d", LocalDate.class), rs.getLong("n"));
        });
        return out;
    }

    /**
     * Cases the Collection Head sent to Recovery on each day (the {@code collection_stage_event} trail; a
     * case sent twice in one day counts once). Recalled cases still count on the day they were sent.
     */
    private Map<LocalDate, Long> enteredByDay(LocalDate from, LocalDate to, LocalDate today) {
        Map<LocalDate, Long> out = new LinkedHashMap<>();
        LocalDate until = to.isAfter(today) ? today : to;
        if (until.isBefore(from)) return out;
        String day = MetricSql.ist("e.created_at");
        String sql = "select " + day + " as d, count(distinct e.case_id) as n from collection_stage_event e"
                + " where e.action = 'SENT_TO_RECOVERY' and " + day + " between :from and :until group by 1";
        metrics.jdbc().query(sql, new MapSqlParameterSource().addValue("from", from).addValue("until", until),
                rs -> {
                    out.put(rs.getObject("d", LocalDate.class), rs.getLong("n"));
                });
        return out;
    }

    /** For an executive view: recovery cases assigned to them, per assignment day. */
    private Map<LocalDate, Long> assignedByDay(LocalDate from, LocalDate to, Set<Long> officers) {
        Map<LocalDate, Long> out = new LinkedHashMap<>();
        String day = MetricSql.ist("cc.recovery_assigned_at");
        String sql = "select " + day + " as d, count(*) as n from " + LATEST_CASE
                + " where cc.recovery_assigned_at is not null and cc.sent_to_recovery_at is not null"
                + " and " + day + " between :from and :to"
                + officerClause("cc.recovery_officer_id", officers) + " group by 1";
        metrics.jdbc().query(sql, periodParams(from, to, officers), rs -> {
            out.put(rs.getObject("d", LocalDate.class), rs.getLong("n"));
        });
        return out;
    }

    /** {settlements proposed, field payments waiting for the Head} on recovery-stage cases today. */
    private long[] pendingApprovals(LocalDate today, Set<Long> officers) {
        MapSqlParameterSource p = officerParams(officers);
        String recoveryCase = " join collection_case c on c.id = x.collection_case_id join loan l on l.id = c.loan_id"
                + " where c.sent_to_recovery_at is not null and " + LIVE
                + officerClause("c.recovery_officer_id", officers);
        Long s = metrics.jdbc().queryForObject("select count(*) from settlement x" + recoveryCase
                + " and x.status = 'PROPOSED'", p, Long.class);
        Long cp = metrics.jdbc().queryForObject("select count(*) from collection_payment x" + recoveryCase
                + " and x.status = 'PENDING_HEAD'", p, Long.class);
        return new long[] {s == null ? 0 : s, cp == null ? 0 : cp};
    }

    // ---- the handoff funnel --------------------------------------------------------------------

    /**
     * Loans due in [from, min(to, today)], followed through: paid by the due date, cured by Collections
     * (closed late without being sent to Recovery), still with Collections (open, past due, not sent), or
     * sent to Recovery (then either closed, or still open). Principal is the money behind each count.
     */
    private Funnel funnel(LocalDate from, LocalDate to, LocalDate today) {
        LocalDate until = to.isAfter(today) ? today : to;
        if (until.isBefore(from)) {
            return new Funnel(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        String sql = "select"
                + " count(*) n, coalesce(sum(l.principal), 0) p,"
                + " count(*) filter (where ontime) n1, coalesce(sum(l.principal) filter (where ontime), 0) p1,"
                + " count(*) filter (where cured) n2, coalesce(sum(l.principal) filter (where cured), 0) p2,"
                + " count(*) filter (where pending) n3, coalesce(sum(l.principal) filter (where pending), 0) p3,"
                + " count(*) filter (where reached) n4, coalesce(sum(l.principal) filter (where reached), 0) p4,"
                + " count(*) filter (where reached and closed) n5,"
                + " coalesce(sum(l.principal) filter (where reached and closed), 0) p5"
                + " from (select l.*,"
                + "   (l.closed_on is not null and l.closed_on <= l.due_date) as ontime,"
                + "   (l.closed_on is not null and l.closed_on > l.due_date and not sent) as cured,"
                + "   (l.closed_on is not null) as closed,"
                + "   sent as reached,"
                + "   (l.closed_on is null and cast(:today as date) - l.due_date >= 1 and not sent) as pending"
                + "   from (select l.*, exists (select 1 from collection_case sc where sc.loan_id = l.id"
                + "           and sc.sent_to_recovery_at is not null) as sent"
                + "         from loan l where l.disbursed_on is not null and l.due_date between :from and :until"
                + "         and l.status <> 'CANCELLED') l) l";
        return metrics.jdbc().queryForObject(sql, new MapSqlParameterSource().addValue("from", from)
                .addValue("until", until).addValue("today", today), (rs, i) -> {
                    long n4 = rs.getLong("n4"), p4 = rs.getLong("p4"), n5 = rs.getLong("n5"), p5 = rs.getLong("p5");
                    return new Funnel(rs.getLong("n"), rs.getLong("p"), rs.getLong("n1"), rs.getLong("p1"),
                            rs.getLong("n2"), rs.getLong("p2"), rs.getLong("n3"), rs.getLong("p3"), n4, p4, n5, p5,
                            n4 - n5, p4 - p5);
                });
    }

    // ---- the team ----------------------------------------------------------------------------

    private List<Officer> officers(List<BookRow> book, Map<Long, Long> owed, Map<Long, PtpState> ptp,
                                   Map<Long, LocalDate> lastContact, LocalDate from, LocalDate to, LocalDate today,
                                   Set<Long> officers) {
        Map<Long, StaffSummary> roster = new LinkedHashMap<>();
        for (StaffSummary s : staffDirectory.listActive(CollectionStage.RECOVERY_EXECUTIVE)) roster.put(s.id(), s);
        for (StaffSummary s : staffDirectory.listActive(CollectionStage.RECOVERY_HEAD)) roster.putIfAbsent(s.id(), s);
        if (officers != null) roster.keySet().retainAll(officers);

        Map<Long, long[]> acc = new HashMap<>(); // open, outstanding, ptpToday, broken, stale
        for (BookRow r : book) {
            long[] a = acc.computeIfAbsent(r.officerId() == null ? -1L : r.officerId(), k -> new long[5]);
            a[0]++;
            a[1] += owed.getOrDefault(r.loanId(), 0L);
            PtpState s = ptp.get(r.loanId());
            if (s == PtpState.DUE_TODAY) a[2]++;
            if (s == PtpState.BROKEN) a[3]++;
            if (isStale(lastContact.get(r.loanId()), today)) a[4]++;
            if (r.officerId() != null && !roster.containsKey(r.officerId())) {
                // A case held by someone no longer active as a recovery role still shows, by name.
                roster.put(r.officerId(), new StaffSummary(r.officerId(), r.officerName(), "", false));
            }
        }
        Map<Long, Long> recovered = byOfficer("select cc.recovery_officer_id as staff, coalesce(sum(p.amount), 0) as v"
                + " from payment p join loan l on l.id = p.loan_id join " + LATEST_CASE + " on cc.loan_id = l.id"
                + " where p.status = 'VERIFIED' and p.paid_on between :from and :to"
                + " and cc.sent_to_recovery_at is not null and p.paid_on >= " + SENT_DAY
                + " and cc.recovery_officer_id is not null group by 1", from, to);
        Map<Long, Long> closed = byOfficer("select cc.recovery_officer_id as staff, count(*) as v from loan l"
                + " join " + LATEST_CASE + " on cc.loan_id = l.id where l.status = 'CLOSED'"
                + " and l.closed_on between :from and :to and cc.sent_to_recovery_at is not null"
                + " and cc.recovery_officer_id is not null group by 1", from, to);
        Map<Long, Long> calls = byOfficer("select i.logged_by_staff_id as staff, count(*) as v from interaction_log i"
                + " where i.logged_by_staff_id is not null and " + MetricSql.ist("i.logged_at") + " between :from and :to"
                + " group by 1", from, to);

        List<Officer> out = new ArrayList<>();
        for (StaffSummary s : roster.values()) {
            long[] a = acc.getOrDefault(s.id(), new long[5]);
            out.add(new Officer(s.id(), s.name(), s.role(), a[0], a[1], recovered.getOrDefault(s.id(), 0L),
                    closed.getOrDefault(s.id(), 0L), calls.getOrDefault(s.id(), 0L), a[2], a[3], a[4]));
        }
        out.sort(Comparator.comparingLong(Officer::outstandingPaise).reversed()
                .thenComparing(o -> o.name() == null ? "" : o.name(), String.CASE_INSENSITIVE_ORDER));
        long[] un = acc.get(-1L);
        if (un != null && officers == null) {
            out.add(0, new Officer(null, "Unallocated", null, un[0], un[1], 0, 0, 0, un[2], un[3], un[4]));
        }
        return out;
    }

    private Map<Long, Long> byOfficer(String sql, LocalDate from, LocalDate to) {
        Map<Long, Long> out = new HashMap<>();
        metrics.jdbc().query(sql, new MapSqlParameterSource().addValue("from", from).addValue("to", to), rs -> {
                    out.put(rs.getLong("staff"), rs.getLong("v"));
                });
        return out;
    }

    // ---- needs attention ------------------------------------------------------------------------

    /**
     * The cases to act on first: unallocated ones, then broken promises, then promises due today, then
     * nobody-has-called-in-a-week — each group biggest balance first.
     */
    private static List<AttentionRow> attention(List<BookRow> book, Map<Long, Long> owed, Map<Long, PtpState> ptp,
                                                Map<Long, LocalDate> lastContact, LocalDate today) {
        record Scored(BookRow r, int rank, String reason) {
        }
        List<Scored> picked = new ArrayList<>();
        for (BookRow r : book) {
            PtpState s = ptp.getOrDefault(r.loanId(), PtpState.NONE);
            LocalDate last = lastContact.get(r.loanId());
            if (r.officerId() == null) {
                picked.add(new Scored(r, 0, "Unallocated — assign a recovery executive"));
            } else if (s == PtpState.BROKEN) {
                picked.add(new Scored(r, 1, "Promise to pay broken"));
            } else if (s == PtpState.DUE_TODAY) {
                picked.add(new Scored(r, 2, "Promise to pay due today"));
            } else if (isStale(last, today)) {
                picked.add(new Scored(r, 3, last == null ? "Never contacted"
                        : "No contact for " + java.time.temporal.ChronoUnit.DAYS.between(last, today) + " days"));
            }
        }
        picked.sort(Comparator.comparingInt(Scored::rank)
                .thenComparing(x -> -owed.getOrDefault(x.r().loanId(), 0L)));
        List<AttentionRow> out = new ArrayList<>();
        for (Scored x : picked.subList(0, Math.min(ATTENTION_ROWS, picked.size()))) {
            BookRow r = x.r();
            LocalDate last = lastContact.get(r.loanId());
            out.add(new AttentionRow(r.loanId(), r.customerId(), r.name(), r.mobile(), r.dpd(),
                    owed.getOrDefault(r.loanId(), 0L), r.officerId(), r.officerName(),
                    last == null ? null : last.toString(), x.reason()));
        }
        return out;
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static MapSqlParameterSource officerParams(Set<Long> officers) {
        MapSqlParameterSource p = new MapSqlParameterSource();
        if (officers != null) p.addValue("officers", officers.isEmpty() ? List.of(-1L) : List.copyOf(officers));
        return p;
    }

    private static MapSqlParameterSource periodParams(LocalDate from, LocalDate to, Set<Long> officers) {
        return officerParams(officers).addValue("from", from).addValue("to", to);
    }

    /** {@code and <column> in (:officers)} when narrowed, else nothing. */
    private static String officerClause(String column, Set<Long> officers) {
        return officers == null ? "" : " and " + column + " in (:officers)";
    }

    /** Compute-on-read outstanding for each loan id, chunked like {@code DashboardService}. */
    private Map<Long, Long> price(Collection<Long> ids, LocalDate asOf) {
        List<Long> distinct = new ArrayList<>(new LinkedHashSet<>(ids));
        Map<Long, Long> out = new HashMap<>();
        for (int i = 0; i < distinct.size(); i += PRICING_CHUNK) {
            List<Loan> loans = loanRepository.findAllById(distinct.subList(i, Math.min(distinct.size(), i + PRICING_CHUNK)));
            Map<Long, OutstandingBreakdown> priced = repayments.outstandingBreakdownsForAll(loans, asOf);
            priced.forEach((id, b) -> out.put(id, b.outstandingPaise()));
        }
        return out;
    }
}
