package com.navix.loan.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoanLettersPdfTest {

    private static final LocalDate DISBURSED = LocalDate.of(2026, 10, 1);
    private static final List<LetterPayment> PAYMENTS = List.of(
            new LetterPayment(LocalDate.of(2026, 11, 24), "Bank transfer", "627222303470", 1_200_000L));

    private static SettlementLetterPdfRenderer.Terms terms(long paid, LocalDate closedOn) {
        return new SettlementLetterPdfRenderer.Terms(41L, 900L, "Asha Verma", 1_000_000L, DISBURSED,
                LocalDate.of(2026, 10, 30), LocalDate.of(2026, 11, 20), 1_900_000L, 1_200_000L, paid, closedOn,
                paid > 0 ? PAYMENTS : List.of());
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
                LocalDate.of(2026, 10, 30), 1_290_000L, null, List.of()))).isEqualTo("%PDF");
        assertThat(head(closure.render(41L, 900L, "Asha Verma", 1_000_000L, DISBURSED,
                LocalDate.of(2026, 11, 25), 1_200_000L, 1_200_000L, PAYMENTS))).isEqualTo("%PDF");
    }

    @Test
    void anOpenSettlementTellsTheBorrowerHowToPayTheBalance() throws Exception {
        String text = text(new SettlementLetterPdfRenderer().render(terms(0L, null)));
        assertThat(text).contains("Repay page").doesNotContain("Payments received");
    }

    @Test
    void aClosedSettlementListsThePaymentsAndDropsThePayInstructions() throws Exception {
        String text = text(new SettlementLetterPdfRenderer().render(terms(1_200_000L, LocalDate.of(2026, 11, 25))));
        assertThat(text).contains("Payments received", "627222303470", "Bank transfer", "24 Nov 2026",
                "has been received in full");
        assertThat(text).doesNotContain("Repay page");
    }

    @Test
    void theSettlementClosureLetterListsThePaymentsButTheNocDoesNot() throws Exception {
        ClosureCertificatePdfRenderer closure = new ClosureCertificatePdfRenderer();
        String settled = text(closure.render(41L, 900L, "Asha Verma", 1_000_000L, DISBURSED,
                LocalDate.of(2026, 11, 25), 1_200_000L, 1_200_000L, PAYMENTS));
        assertThat(settled).contains("Payments received", "627222303470", "Total received");
        String noc = text(closure.render(41L, 900L, "Asha Verma", 1_000_000L, DISBURSED,
                LocalDate.of(2026, 10, 30), 1_290_000L, null, PAYMENTS));
        assertThat(noc).doesNotContain("Payments received");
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

    private static String text(byte[] pdf) throws Exception {
        PdfReader reader = new PdfReader(pdf);
        try {
            return new PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
    }
}
