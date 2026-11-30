package com.navix.loan.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class LoanLettersPdfTest {

    private static final LocalDate DISBURSED = LocalDate.of(2026, 10, 1);

    private static SettlementLetterPdfRenderer.Terms terms(long paid, LocalDate closedOn) {
        return new SettlementLetterPdfRenderer.Terms(41L, 900L, "Asha Verma", 1_000_000L, DISBURSED,
                LocalDate.of(2026, 10, 30), LocalDate.of(2026, 11, 20), 1_900_000L, 1_200_000L, paid, closedOn);
    }

    @Test
    void settlementTermsWorkOutTheWaiverAndTheBalance() {
        var open = terms(200_000L, null);
        assertThat(open.waiverPaise()).isEqualTo(700_000L);
        assertThat(open.balancePaise()).isEqualTo(1_000_000L);
        // A settled-and-closed loan owes nothing more, whatever the arithmetic says.
        assertThat(terms(1_200_000L, LocalDate.of(2026, 11, 25)).balancePaise()).isZero();
    }

    @Test
    void bothLettersRenderAsPdf() {
        assertThat(head(new SettlementLetterPdfRenderer().render(terms(0L, null)))).isEqualTo("%PDF");
        ClosureCertificatePdfRenderer closure = new ClosureCertificatePdfRenderer();
        assertThat(head(closure.render(41L, 900L, "Asha Verma", 1_000_000L, DISBURSED,
                LocalDate.of(2026, 10, 30), 1_290_000L, null))).isEqualTo("%PDF");
        assertThat(head(closure.render(41L, 900L, "Asha Verma", 1_000_000L, DISBURSED,
                LocalDate.of(2026, 11, 25), 1_200_000L, 1_200_000L))).isEqualTo("%PDF");
    }

    @Test
    void fileNamesNameTheDocument() {
        assertThat(ClosureCertificatePdfRenderer.fileName(41L, false)).isEqualTo("DhanBoost-NOC-41.pdf");
        assertThat(ClosureCertificatePdfRenderer.fileName(41L, true))
                .isEqualTo("DhanBoost-Settlement-Closure-Letter-41.pdf");
        assertThat(SettlementLetterPdfRenderer.fileName(41L)).isEqualTo("DhanBoost-Settlement-Letter-41.pdf");
    }

    private static String head(byte[] pdf) {
        return new String(pdf, 0, 4, StandardCharsets.US_ASCII);
    }
}
