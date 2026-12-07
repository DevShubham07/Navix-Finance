package com.navix.app.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.navix.loan.kft.KftReferral;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class PartnerLoansDashboardServiceTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static KftReferral row(long id, long customer, String product, String source, String status, LocalDate day) {
        KftReferral r = new KftReferral();
        r.setId(id);
        r.setCustomerId(customer);
        r.setProduct(product);
        r.setSource(source);
        r.setStatus(status);
        r.setCreatedAt(day.atTime(12, 0).atZone(IST).toInstant());
        return r;
    }

    private final LocalDate d1 = LocalDate.of(2026, 12, 1);
    private final LocalDate d3 = LocalDate.of(2026, 12, 3);
    private final List<KftReferral> rows = List.of(
            row(3, 1, "BUSINESS", "SIGNUP", "SENT", d1),
            row(2, 2, "PERSONAL", "DASHBOARD", "FAILED", d1),
            row(1, 1, "PERSONAL", "DASHBOARD", "SENT", d3));

    @Test
    void zeroFillsEveryDayAndCountsAll() {
        var out = PartnerLoansDashboardService.build(rows, "ALL", d1, d3);

        assertThat(out.daily()).extracting(PartnerLoansDashboardService.Day::date)
                .containsExactly("2026-12-01", "2026-12-02", "2026-12-03");
        assertThat(out.daily().get(1)).isEqualTo(new PartnerLoansDashboardService.Day("2026-12-02", 0, 0, 0));
        assertThat(out.daily().get(0)).isEqualTo(new PartnerLoansDashboardService.Day("2026-12-01", 1, 0, 1));
        assertThat(out.totals()).isEqualTo(new PartnerLoansDashboardService.Totals(3, 2, 2, 1));
        assertThat(out.bySource()).containsEntry("SIGNUP", 1L).containsEntry("DASHBOARD", 2L);
        assertThat(out.records()).hasSize(3);
    }

    @Test
    void productFilterScopesTotalsAndRecords() {
        var out = PartnerLoansDashboardService.build(rows, "PERSONAL", d1, d3);

        assertThat(out.totals()).isEqualTo(new PartnerLoansDashboardService.Totals(2, 2, 1, 1));
        assertThat(out.byProduct().get("BUSINESS").handovers()).isZero();
        assertThat(out.byProduct().get("PERSONAL").handovers()).isEqualTo(2);
        assertThat(out.records()).extracting(PartnerLoansDashboardService.Record::product).containsOnly("PERSONAL");
    }
}
