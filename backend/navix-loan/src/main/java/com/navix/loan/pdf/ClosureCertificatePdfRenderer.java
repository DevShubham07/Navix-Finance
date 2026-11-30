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
 * The borrower's closure document for a CLOSED loan: a <b>No Objection Certificate (NOC)</b> when the
 * loan was repaid in full, or a <b>Settlement Closure Letter</b> when an approved full &amp; final
 * settlement closed it. E-mailed by the NOC sweep from the second day after closure (once every
 * payment has reconciled, {@code NocService}) and downloadable from Past loans and the staff
 * Customer 360. Pure / stateless, rendered on demand; dated the loan's closing day so every render
 * reads the same.
 */
@Component
public class ClosureCertificatePdfRenderer {

    /** File names, shared by the download endpoint and the NOC e-mail so both say the same thing. */
    public static String fileName(long loanId, boolean settled) {
        return settled ? "DhanBoost-Settlement-Closure-Letter-" + loanId + ".pdf" : "DhanBoost-NOC-" + loanId + ".pdf";
    }

    /** The document's name as the borrower reads it (e-mail copy, buttons). */
    public static String documentName(boolean settled) {
        return settled ? "Settlement Closure Letter" : "No Objection Certificate (NOC)";
    }

    /**
     * @param settledAmountPaise the approved settlement figure, or {@code null} for a loan repaid in full
     * @param payments           the VERIFIED payments; listed under "Payments received" on the
     *                           Settlement Closure Letter only (the NOC states the total)
     */
    public byte[] render(long loanId, Long applicationId, String borrowerName, long principalPaise,
                         LocalDate disbursedOn, LocalDate closedOn, long totalPaidPaise,
                         Long settledAmountPaise, List<LetterPayment> payments) {
        boolean settled = settledAmountPaise != null;
        String name = LetterPdf.nameOrDefault(borrowerName);
        Document doc = new Document(PageSize.A4, 54, 54, 36, 30);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            SimulationStamp.apply(PdfWriter.getInstance(doc, out));
            doc.open();

            LetterPdf.header(doc, settled ? "SETTLEMENT CLOSURE LETTER" : "NO OBJECTION CERTIFICATE");
            LetterPdf.reference(doc, "DB/" + (settled ? "SCL" : "NOC") + "/" + loanId, closedOn);
            LetterPdf.title(doc, settled ? "Settlement Closure Letter" : "No Objection Certificate",
                    "To whomsoever it may concern");

            if (settled) {
                LetterPdf.body(doc, "This is to certify that " + name + " has paid " + rs(settledAmountPaise)
                        + " towards loan account no. " + loanId + " as a full and final settlement "
                        + "approved by us. The loan account was closed on " + date(closedOn)
                        + " and no further amount is payable by the borrower under this loan.", 14);
            } else {
                LetterPdf.body(doc, "This is to certify that " + name + " has repaid loan account no. " + loanId
                        + " in full, together with all applicable interest and charges. There are no "
                        + "dues outstanding under this loan, and the loan account was closed on "
                        + date(closedOn) + ".", 8);
                LetterPdf.body(doc, "We have no objection to the closure of this loan account and hold no "
                        + "further claim against the borrower under it.", 14);
            }

            PdfPTable kv = LetterPdf.table();
            row(kv, "Borrower", name);
            row(kv, "Loan account no.", String.valueOf(loanId));
            row(kv, "Application no.", applicationId == null ? "—" : String.valueOf(applicationId));
            row(kv, "Loan amount (principal)", rs(principalPaise));
            row(kv, "Disbursed on", date(disbursedOn));
            row(kv, settled ? "Settlement amount" : "Total amount repaid",
                    rs(settled ? settledAmountPaise : totalPaidPaise));
            row(kv, "Closed on", date(closedOn));
            row(kv, "Outstanding balance", rs(0));
            doc.add(kv);
            if (settled) {
                LetterPdf.payments(doc, payments);
            }

            LetterPdf.signOff(doc);
            doc.close();
            return out.toByteArray();
        } catch (DocumentException e) {
            throw new IllegalStateException("Failed to render closure certificate PDF", e);
        }
    }
}
