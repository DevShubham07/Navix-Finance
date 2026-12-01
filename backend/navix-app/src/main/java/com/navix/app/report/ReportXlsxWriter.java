package com.navix.app.report;

import com.navix.app.report.ReportDtos.Column;
import com.navix.app.report.ReportDtos.ColumnType;
import com.navix.app.report.ReportDtos.Report;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;

/**
 * Renders a generated {@link Report} as one .xlsx sheet — the same rows the JSON preview, CSV and PDF
 * carry, but with typed cells: money as a 2-decimal rupee number, dates and timestamps (shown in IST)
 * as real date cells. Text is formula-neutralised exactly like the CSV export (a leading {@code =},
 * {@code +}, {@code -}, {@code @}, tab or CR gets an apostrophe), though fastexcel never writes a
 * string as a formula in the first place.
 */
final class ReportXlsxWriter {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String MONEY_FORMAT = "#,##0.00";
    private static final String DATE_FORMAT = "dd-mmm-yyyy";
    private static final String DATETIME_FORMAT = "dd-mmm-yyyy hh:mm";

    private ReportXlsxWriter() {
    }

    static byte[] write(Report r) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (Workbook wb = new Workbook(out, "DhanBoost", "1.0")) {
            Worksheet ws = wb.newWorksheet("Report");
            int row = 0;
            ws.value(row, 0, "DhanBoost report");
            ws.value(row++, 1, text(r.title()));
            ws.value(row, 0, "About");
            ws.value(row++, 1, text(r.description()));
            ws.value(row, 0, "Period");
            ws.value(row++, 1, period(r));
            ws.value(row, 0, "Generated");
            ws.value(row++, 1, r.generatedAt());
            ws.value(row, 0, "Rows");
            ws.value(row++, 1, r.rows().size());
            for (var f : r.summary()) {
                ws.value(row, 0, text(f.type() == ColumnType.MONEY ? f.label() + " (Rs.)" : f.label()));
                cell(ws, row++, 1, f.type(), f.value());
            }
            row++;
            List<Column> cols = r.columns();
            for (int c = 0; c < cols.size(); c++) {
                ws.value(row, c, text(cols.get(c).label()));
                ws.style(row, c).bold().set();
                ws.width(c, Math.max(14, Math.min(40, cols.get(c).label().length() + 4)));
            }
            row++;
            for (List<Object> data : r.rows()) {
                for (int c = 0; c < cols.size(); c++) {
                    cell(ws, row, c, cols.get(c).type(), c < data.size() ? data.get(c) : null);
                }
                row++;
            }
            if (!r.notes().isEmpty()) {
                row++;
                for (String n : r.notes()) {
                    ws.value(row++, 0, text(n));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static String period(Report r) {
        if (r.dateBasis() == null) return "Live snapshot as of the time generated (not period-filtered)";
        if (r.from() == null || r.to() == null) return "All time (by " + r.dateBasis().toLowerCase() + ")";
        return r.from() + " to " + r.to() + " (by " + r.dateBasis().toLowerCase() + ")";
    }

    private static void cell(Worksheet ws, int row, int col, ColumnType type, Object v) {
        if (v == null || "".equals(v)) return;
        try {
            switch (type) {
                case MONEY -> {
                    ws.value(row, col, BigDecimal.valueOf(((Number) v).longValue(), 2));
                    ws.style(row, col).format(MONEY_FORMAT).set();
                }
                case NUMBER -> {
                    if (v instanceof Number n) ws.value(row, col, n);
                    else ws.value(row, col, text(v.toString()));
                }
                case DATE -> {
                    ws.value(row, col, LocalDate.parse(v.toString()));
                    ws.style(row, col).format(DATE_FORMAT).set();
                }
                case DATETIME -> {
                    ws.value(row, col, Instant.parse(v.toString()).atZone(IST).toLocalDateTime());
                    ws.style(row, col).format(DATETIME_FORMAT).set();
                }
                case BOOL -> ws.value(row, col, v instanceof Boolean b ? b : Boolean.parseBoolean(v.toString()));
                default -> ws.value(row, col, text(v.toString()));
            }
        } catch (RuntimeException e) {
            // A cell that does not parse as its column's type is written as plain text, never dropped.
            ws.value(row, col, text(v.toString()));
        }
    }

    /** Formula-neutralise a text cell the way the CSV export does. */
    static String text(String s) {
        if (s == null || s.isEmpty()) return s;
        char c = s.charAt(0);
        return c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r' ? "'" + s : s;
    }
}
