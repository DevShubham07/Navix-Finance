package com.navix.loan.pdf;

import static com.navix.loan.pdf.LetterPdf.date;
import static com.navix.loan.pdf.LetterPdf.row;
import static com.navix.loan.pdf.LetterPdf.rs;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.PageSize;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The <b>Settlement Letter</b>: the terms of a full &amp; final settlement a Collection Head approved,
 * available from the moment of approval (before the borrower pays it) — what was owed on the
 * approval day, the agreed figure, the waiver, what has been paid and what is still payable to
 * settle. Once the settlement is paid the loan closes and the {@link ClosureCertificatePdfRenderer
 * Settlement Closure Letter} becomes the closure document; this letter stays downloadable as the
 * record of the terms. Pure / stateless; dated the approval day.
 */
@Component
public class SettlementLetterPdfRenderer {

    public static String fileName(long loanId) {
        return "DhanBoost-Settlement-Letter-" + loanId + ".pdf";
    }

    /**
     * The figures the letter states, all integer paise.
     *
     * @param totalDuesPaise principal + interest + late penalty accrued as of {@code approvedOn},
     *                       before any payment
     * @param paidPaise      VERIFIED payments to date (they count towards the settlement figure)
     * @param closedOn       the day the loan closed, or {@code null} while it is still open
     * @param payments       the VERIFIED payments behind {@code paidPaise}, listed under "Payments received"
     */
    public record Terms(long loanId, Long applicationId, String borrowerName, long principalPaise,
                        LocalDate disbursedOn, LocalDate dueDate, LocalDate approvedOn,
                        long totalDuesPaise, long settlementPaise, long paidPaise, LocalDate closedOn,
                        List<LetterPayment> payments) {

        public long waiverPaise() {
            return Math.max(0L, totalDuesPaise - settlementPaise);
        }

        public long balancePaise() {
            return closedOn != null ? 0L : Math.max(0L, settlementPaise - paidPaise);
        }
    }

    public byte[] render(Terms t) {
        String name = LetterPdf.nameOrDefault(t.borrowerName());
        Document doc = new Document(PageSize.A4, 54, 54, 36, 30);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            SimulationStamp.apply(PdfWriter.getInstance(doc, out));
            doc.open();

            LetterPdf.header(doc, "SETTLEMENT LETTER");
            LetterPdf.reference(doc, "DB/STL/" + t.loanId(), t.approvedOn());
            LetterPdf.title(doc, "Settlement Letter", "Full & final settlement of loan account no. " + t.loanId());

            LetterPdf.body(doc, "Dear " + name + ",", 8);
            LetterPdf.body(doc, "With reference to your loan account no. " + t.loanId() + ", we confirm that we "
                    + "have agreed to accept " + rs(t.settlementPaise()) + " as a one-time full and final "
                    + "settlement of the dues on this account, against total dues of " + rs(t.totalDuesPaise())
                    + " as on " + date(t.approvedOn()) + ".", 14);

            PdfPTable kv = LetterPdf.table();
            row(kv, "Borrower", name);
            row(kv, "Loan account no.", String.valueOf(t.loanId()));
            row(kv, "Application no.", t.applicationId() == null ? "—" : String.valueOf(t.applicationId()));
            row(kv, "Loan amount (principal)", rs(t.principalPaise()));
            row(kv, "Disbursed on", date(t.disbursedOn()));
            row(kv, "Due date", date(t.dueDate()));
            row(kv, "Total dues as on " + date(t.approvedOn()), rs(t.totalDuesPaise()));
            row(kv, "Settlement amount (full & final)", rs(t.settlementPaise()));
            row(kv, "Waiver", rs(t.waiverPaise()));
            row(kv, "Paid till date", rs(t.paidPaise()));
            row(kv, "Balance payable to settle", rs(t.balancePaise()));
            if (t.closedOn() != null) {
                row(kv, "Status", "Settled — loan closed on " + date(t.closedOn()));
            }
            doc.add(kv);
            LetterPdf.payments(doc, t.payments());

            LetterPdf.body(doc, "", 6);
            if (t.closedOn() != null) {
                // Already settled: the "how to pay the balance" steps no longer apply.
                LetterPdf.body(doc, "The settlement amount has been received in full and the loan account was "
                        + "closed on " + date(t.closedOn()) + ". No further amount is payable under this loan; "
                        + "a Settlement Closure Letter has been issued to you.", 0);
            } else {
                LetterPdf.body(doc, "1. Payments already made on this loan count towards the settlement amount.", 2);
                LetterPdf.body(doc, "2. The balance can be paid from the Repay page of your DhanBoost account.", 2);
                LetterPdf.body(doc, "3. Once the settlement amount is received and reconciled, the loan account "
                        + "will be closed and a Settlement Closure Letter will be issued to you.", 0);
            }

            LetterPdf.signOff(doc);
            doc.close();
            return out.toByteArray();
        } catch (DocumentException e) {
            throw new IllegalStateException("Failed to render settlement letter PDF", e);
        }
    }
}
