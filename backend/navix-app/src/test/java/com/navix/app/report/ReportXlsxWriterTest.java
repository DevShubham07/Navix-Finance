package com.navix.app.report;

import static org.assertj.core.api.Assertions.assertThat;

import com.navix.app.report.ReportDtos.Column;
import com.navix.app.report.ReportDtos.ColumnType;
import com.navix.app.report.ReportDtos.Fact;
import com.navix.app.report.ReportDtos.Report;
import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.CellType;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.Row;
import org.junit.jupiter.api.Test;

class ReportXlsxWriterTest {

    @Test
    void roundTripsTypedCellsAndNeutralisesFormulas() throws Exception {
        List<Column> cols = List.of(Column.text("t", "Text"), Column.number("n", "Count"), Column.money("m", "Amount (Rs.)"),
                Column.date("d", "Day"), Column.dateTime("dt", "At"), Column.bool("b", "Flag"));
        List<List<Object>> rows = new ArrayList<>();
        rows.add(new ArrayList<>(Arrays.asList("=HYPERLINK(\"http://x\")", 7L, 1234567L, "2026-10-05",
                "2026-10-05T04:30:00Z", true)));
        rows.add(new ArrayList<>(Arrays.asList("plain", null, null, null, null, false)));
        Report r = new Report("k", "cat", "Title", "About", "Mandate created date", "2026-10-01", "2026-10-31",
                "2026-11-01T00:00:00Z", cols, rows, List.of(new Fact("Total", 12500L, ColumnType.MONEY)),
                List.of("a note"), false, true);

        byte[] bytes = ReportXlsxWriter.write(r);

        List<Row> sheet;
        try (ReadableWorkbook wb = new ReadableWorkbook(new ByteArrayInputStream(bytes))) {
            sheet = wb.getFirstSheet().read();
        }
        int header = -1;
        for (int i = 0; i < sheet.size(); i++) {
            if ("Text".equals(sheet.get(i).getCellText(0))) header = i;
        }
        assertThat(header).isPositive();
        Row first = sheet.get(header + 1);
        Cell formula = first.getCell(0);
        assertThat(formula.getType()).isEqualTo(CellType.STRING);
        assertThat(formula.asString()).isEqualTo("'=HYPERLINK(\"http://x\")");
        assertThat(first.getCell(1).asNumber().longValue()).isEqualTo(7);
        assertThat(first.getCell(2).asNumber().doubleValue()).isEqualTo(12345.67);
        assertThat(first.getCell(3).asDate()).isEqualTo(LocalDate.of(2026, 10, 5).atStartOfDay());
        // 04:30Z is 10:00 IST
        assertThat(first.getCell(4).asDate()).isEqualTo(LocalDateTime.of(2026, 10, 5, 10, 0));
        assertThat(first.getCell(5).asBoolean()).isTrue();
        Row second = sheet.get(header + 2);
        assertThat(second.getCellText(0)).isEqualTo("plain");
        assertThat(second.getCellText(2)).isEmpty();
        // the headline figure is a money number too (125.00 rupees)
        boolean fact = sheet.stream().anyMatch(x -> "Total (Rs.)".equals(x.getCellText(0))
                && x.getCell(1).asNumber().doubleValue() == 125.0);
        assertThat(fact).isTrue();
    }

    @Test
    void neutraliseOnlyTheDangerousLeadingCharacters() {
        for (String s : new String[] {"=1+1", "+1", "-1", "@SUM(A1)", "\tx", "\rx"}) {
            assertThat(ReportXlsxWriter.text(s)).isEqualTo("'" + s);
        }
        assertThat(ReportXlsxWriter.text("Asha")).isEqualTo("Asha");
        assertThat(ReportXlsxWriter.text(null)).isNull();
    }
}
