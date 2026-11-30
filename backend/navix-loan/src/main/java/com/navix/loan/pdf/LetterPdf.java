package com.navix.loan.pdf;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.draw.LineSeparator;
import java.awt.Color;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * The shared look of the borrower's one-page letters (the NOC / settlement closure letter and the
 * settlement letter): brand header, a reference line, a label/value table, the signature block and
 * the platform/lender footer. Package-private helpers only — each renderer owns its own wording.
 *
 * <p>Amounts carry an "Rs " prefix: the base-14 PDF fonts have no ₹ glyph.
 */
final class LetterPdf {

    static final Color NAVY = new Color(10, 37, 64);
    static final Color GREY = new Color(120, 130, 140);
    static final Color INK = new Color(33, 43, 54);
    static final Color LINE = new Color(190, 196, 204);

    static final Font WORDMARK = new Font(Font.HELVETICA, 17, Font.BOLD, NAVY);
    static final Font TITLE = new Font(Font.HELVETICA, 10, Font.BOLD, GREY);
    static final Font HEADING = new Font(Font.HELVETICA, 15, Font.BOLD, NAVY);
    static final Font META = new Font(Font.HELVETICA, 8.5f, Font.NORMAL, GREY);
    static final Font LABEL = new Font(Font.HELVETICA, 9, Font.NORMAL, GREY);
    static final Font VALUE = new Font(Font.HELVETICA, 9.5f, Font.BOLD, INK);
    static final Font BODY = new Font(Font.HELVETICA, 10, Font.NORMAL, INK);
    static final Font SIGN = new Font(Font.HELVETICA, 9.5f, Font.BOLD, NAVY);
    static final Font FOOTER = new Font(Font.HELVETICA, 8, Font.ITALIC, GREY);

    /** The DhanBoost mark (copy of frontend/public/dhanboost-mark.png); null if missing → text-only header. */
    private static final byte[] LOGO = loadLogo();

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private LetterPdf() {
    }

    /** Brand on the left, the document's name in small caps on the right, then a rule. */
    static void header(Document doc, String documentTitle) throws DocumentException {
        PdfPTable header = new PdfPTable(2);
        header.setWidthPercentage(100);
        header.setWidths(new float[] {2f, 1.4f});
        header.addCell(brand());
        PdfPCell docTitle = borderless(new Phrase(documentTitle, TITLE), Element.ALIGN_RIGHT);
        docTitle.setVerticalAlignment(Element.ALIGN_MIDDLE);
        header.addCell(docTitle);
        doc.add(header);
        doc.add(rule());
    }

    static void reference(Document doc, String ref, LocalDate dated) throws DocumentException {
        doc.add(spaced(new Paragraph("Ref: " + ref + "    Date: " + date(dated), META), 10, 14));
    }

    static void title(Document doc, String title, String subtitle) throws DocumentException {
        Paragraph t = new Paragraph(title, HEADING);
        t.setAlignment(Element.ALIGN_CENTER);
        doc.add(spaced(t, 0, 4));
        Paragraph s = new Paragraph(subtitle, META);
        s.setAlignment(Element.ALIGN_CENTER);
        doc.add(spaced(s, 0, 14));
    }

    static void body(Document doc, String text, float after) throws DocumentException {
        Paragraph p = new Paragraph(text, BODY);
        p.setLeading(15);
        p.setAlignment(Element.ALIGN_JUSTIFIED);
        doc.add(spaced(p, 0, after));
    }

    static PdfPTable table() throws DocumentException {
        PdfPTable kv = new PdfPTable(2);
        kv.setWidthPercentage(100);
        kv.setWidths(new float[] {1.4f, 1f});
        return kv;
    }

    static void row(PdfPTable t, String label, String value) {
        t.addCell(kvCell(new Phrase(label, LABEL)));
        t.addCell(kvCell(new Phrase(value, VALUE)));
    }

    /**
     * "Payments received": one row per verified payment (date, mode, reference, amount) and a total.
     * Adds nothing when there are none.
     */
    static void payments(Document doc, List<LetterPayment> payments) throws DocumentException {
        if (payments == null || payments.isEmpty()) {
            return;
        }
        doc.add(spaced(new Paragraph("Payments received", SIGN), 12, 6));
        PdfPTable t = new PdfPTable(4);
        t.setWidthPercentage(100);
        t.setWidths(new float[] {1f, 1.1f, 1.7f, 1f});
        for (String h : new String[] {"Date", "Mode", "Reference", "Amount"}) {
            t.addCell(kvCell(new Phrase(h, LABEL)));
        }
        long total = 0L;
        for (LetterPayment p : payments) {
            t.addCell(kvCell(new Phrase(date(p.paidOn()), VALUE)));
            t.addCell(kvCell(new Phrase(p.mode() == null ? "—" : p.mode(), VALUE)));
            t.addCell(kvCell(new Phrase(p.reference() == null || p.reference().isBlank() ? "—" : p.reference(), VALUE)));
            t.addCell(kvCell(new Phrase(rs(p.amountPaise()), VALUE)));
            total += p.amountPaise();
        }
        PdfPCell label = kvCell(new Phrase("Total received", LABEL));
        label.setColspan(3);
        t.addCell(label);
        t.addCell(kvCell(new Phrase(rs(total), VALUE)));
        doc.add(t);
    }

    /** Signatory block, the computer-generated note, then the platform/lender footer. */
    static void signOff(Document doc) throws DocumentException {
        doc.add(spaced(new Paragraph("For NAVIX Finance Private Limited (DhanBoost)", SIGN), 30, 18));
        doc.add(new Paragraph("Authorised Signatory", BODY));
        doc.add(spaced(new Paragraph("This is a computer-generated document and does not require a "
                + "physical signature.", META), 4, 24));
        doc.add(rule());
        Paragraph footer = new Paragraph(
                "DhanBoost is operated by NAVIX Finance Private Limited (CIN U64990HR2026PTC144926) as "
                        + "technology service provider. Lender: MLB Securities Private Limited "
                        + "(CIN U74899DL1995PTC067535, RBI Registration No. 14.00526).", FOOTER);
        footer.setAlignment(Element.ALIGN_CENTER);
        doc.add(footer);
    }

    /** Rupees with paise (a letter states the exact figure), Indian digit grouping. */
    static String rs(long paise) {
        NumberFormat in = NumberFormat.getInstance(new Locale("en", "IN"));
        in.setMinimumFractionDigits(2);
        in.setMaximumFractionDigits(2);
        return "Rs " + in.format(BigDecimal.valueOf(paise).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
    }

    static String date(LocalDate d) {
        return d == null ? "—" : DATE.format(d);
    }

    static String nameOrDefault(String borrowerName) {
        return borrowerName == null || borrowerName.isBlank() ? "the borrower" : borrowerName;
    }

    static Paragraph spaced(Paragraph p, float before, float after) {
        p.setSpacingBefore(before);
        p.setSpacingAfter(after);
        return p;
    }

    /** Logo + "DhanBoost" wordmark side by side, vertically centred. */
    private static PdfPCell brand() throws DocumentException {
        if (LOGO == null) {
            return borderless(new Phrase("DhanBoost", WORDMARK), Element.ALIGN_LEFT);
        }
        PdfPTable inner = new PdfPTable(2);
        inner.setWidthPercentage(100);
        inner.setWidths(new float[] {0.32f, 2f});
        try {
            Image mark = Image.getInstance(LOGO);
            mark.scaleToFit(34, 34);
            PdfPCell logo = new PdfPCell(mark, false);
            logo.setBorder(Rectangle.NO_BORDER);
            logo.setVerticalAlignment(Element.ALIGN_MIDDLE);
            inner.addCell(logo);
        } catch (java.io.IOException e) {
            return borderless(new Phrase("DhanBoost", WORDMARK), Element.ALIGN_LEFT);
        }
        PdfPCell word = borderless(new Phrase("DhanBoost", WORDMARK), Element.ALIGN_LEFT);
        word.setVerticalAlignment(Element.ALIGN_MIDDLE);
        word.setPaddingLeft(6);
        inner.addCell(word);
        PdfPCell holder = new PdfPCell(inner);
        holder.setBorder(Rectangle.NO_BORDER);
        holder.setVerticalAlignment(Element.ALIGN_MIDDLE);
        return holder;
    }

    private static byte[] loadLogo() {
        try (InputStream in = LetterPdf.class.getResourceAsStream("/brand/dhanboost-mark.png")) {
            return in == null ? null : in.readAllBytes();
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private static PdfPCell kvCell(Phrase p) {
        PdfPCell c = new PdfPCell(p);
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColor(LINE);
        c.setBorderWidth(0.4f);
        c.setPaddingTop(4);
        c.setPaddingBottom(4);
        return c;
    }

    private static PdfPCell borderless(Phrase p, int align) {
        PdfPCell c = new PdfPCell(p);
        c.setBorder(Rectangle.NO_BORDER);
        c.setHorizontalAlignment(align);
        return c;
    }

    private static Paragraph rule() {
        Paragraph p = new Paragraph();
        p.add(new Chunk(new LineSeparator(0.8f, 100, LINE, Element.ALIGN_CENTER, -2)));
        p.setSpacingBefore(4);
        return p;
    }
}
