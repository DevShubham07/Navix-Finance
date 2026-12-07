package com.navix.app.dashboard;

import com.navix.common.exception.BusinessException;
import com.navix.common.security.ActorContext;
import com.navix.common.security.CurrentActor;
import com.navix.loan.kft.KftReferral;
import com.navix.loan.kft.KftReferralRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Admin dashboard's "Partner loans" tab: our side of the KFT (Aurix) handovers only. KFT's own loan status
 * needs {@code fetch_leads}, which does not work yet, so there are no approval or disbursal figures.
 */
@Service
@RequiredArgsConstructor
public class PartnerLoansDashboardService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MAX_RECORDS = 500;
    private static final int MAX_SPAN_DAYS = 366;

    private final KftReferralRepository repository;

    public record Totals(long handovers, long uniqueCustomers, long sent, long failed) {
    }

    public record ProductStat(long handovers, long sent, long failed) {
    }

    public record Day(String date, long business, long personal, long failed) {
    }

    public record Record(Long id, Instant createdAt, Long customerId, String mobile, String partnerCustomerId,
                         String product, String source, String status, String errorCode, String utmCode,
                         Instant consentAt) {
    }

    public record PartnerLoans(Totals totals, Map<String, ProductStat> byProduct, Map<String, Long> bySource,
                               List<Day> daily, List<Record> records) {
    }

    @Transactional(readOnly = true)
    public PartnerLoans partnerLoans(String product, String from, String to) {
        CurrentActor actor = ActorContext.get();
        if (actor == null || !"ADMIN".equals(actor.role())) {
            throw new BusinessException("FORBIDDEN_ROLE", "This action requires role ADMIN");
        }
        String p = product == null || product.isBlank() ? "ALL" : product.trim().toUpperCase();
        if (!List.of("ALL", "BUSINESS", "PERSONAL").contains(p)) {
            throw new BusinessException("INVALID_PRODUCT", "product must be ALL, BUSINESS or PERSONAL");
        }
        LocalDate t = DashboardService.parseDate(to, LocalDate.now(IST));
        LocalDate f = DashboardService.parseDate(from, t.minusDays(29));
        if (f.isAfter(t) || ChronoUnit.DAYS.between(f, t) > MAX_SPAN_DAYS) {
            throw new BusinessException("INVALID_RANGE", "from must not be after to, and the span at most "
                    + MAX_SPAN_DAYS + " days");
        }
        List<KftReferral> rows = repository.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByIdDesc(
                f.atStartOfDay(IST).toInstant(), t.plusDays(1).atStartOfDay(IST).toInstant());
        return build(rows, p, f, t);
    }

    /** Pure aggregation: rows are filtered to {@code product}; every day in [from, to] is present, zero-filled. */
    static PartnerLoans build(List<KftReferral> all, String product, LocalDate from, LocalDate to) {
        List<KftReferral> rows = all.stream()
                .filter(r -> product.equals("ALL") || product.equals(r.getProduct())).toList();
        Map<LocalDate, long[]> days = new LinkedHashMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            days.put(d, new long[3]);
        }
        Map<String, long[]> byProduct = new LinkedHashMap<>();
        byProduct.put("BUSINESS", new long[3]);
        byProduct.put("PERSONAL", new long[3]);
        Map<String, Long> bySource = new LinkedHashMap<>();
        bySource.put("SIGNUP", 0L);
        bySource.put("DASHBOARD", 0L);
        long sent = 0;
        long failed = 0;
        var customers = new HashSet<Long>();
        for (KftReferral r : rows) {
            boolean fail = "FAILED".equals(r.getStatus());
            customers.add(r.getCustomerId());
            if (fail) {
                failed++;
            } else {
                sent++;
            }
            long[] bp = byProduct.get(r.getProduct());
            bp[0]++;
            bp[fail ? 2 : 1]++;
            bySource.merge(r.getSource(), 1L, Long::sum);
            long[] day = days.get(r.getCreatedAt().atZone(IST).toLocalDate());
            if (day != null) {
                day[fail ? 2 : "BUSINESS".equals(r.getProduct()) ? 0 : 1]++;
            }
        }
        Map<String, ProductStat> bp = new LinkedHashMap<>();
        byProduct.forEach((k, v) -> bp.put(k, new ProductStat(v[0], v[1], v[2])));
        List<Day> daily = new ArrayList<>();
        days.forEach((d, v) -> daily.add(new Day(d.toString(), v[0], v[1], v[2])));
        List<Record> records = rows.stream().limit(MAX_RECORDS)
                .map(r -> new Record(r.getId(), r.getCreatedAt(), r.getCustomerId(), r.getMobile(),
                        r.getPartnerCustomerId(), r.getProduct(), r.getSource(), r.getStatus(), r.getErrorCode(),
                        r.getUtmCode(), r.getConsentAt())).toList();
        return new PartnerLoans(new Totals(rows.size(), customers.size(), sent, failed), bp, bySource, daily, records);
    }
}
