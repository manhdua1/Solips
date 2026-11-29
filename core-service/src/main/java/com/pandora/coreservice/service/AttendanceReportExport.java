package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.AttendanceDto;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

public final class AttendanceReportExport {
    private static final List<String> HEADER = List.of("workDate", "employeeId", "employeeCode", "employeeFullName",
            "workedMinutes", "lateMinutes", "earlyLeaveMinutes", "absentCount", "missingOut", "holiday");

    private AttendanceReportExport() {}

    public static byte[] csv(List<AttendanceDto.Daily> rows) {
        var output = new StringBuilder(String.join(",", HEADER)).append("\r\n");
        for (var row : rows) {
            var values = values(row);
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    output.append(',');
                }
                Object value = values.get(i);
                output.append(value instanceof String text ? csvText(text) : value);
            }
            output.append("\r\n");
        }
        return output.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String csvText(String text) {
        var firstContent = text.codePoints().dropWhile(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)
            || Character.isISOControl(c) || Character.getType(c) == Character.FORMAT).findFirst();
        if ((!text.isEmpty() && "\t\r\n".indexOf(text.charAt(0)) >= 0)
            || (firstContent.isPresent() && "=+-@\uFF1D\uFF0B\uFF0D\uFF20".indexOf(firstContent.getAsInt()) >= 0)) {
            text = "'" + text;
        }
        return '"' + text.replace("\"", "\"\"") + '"';
    }

    public static byte[] xlsx(List<AttendanceDto.Daily> rows) throws IOException {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Attendance");
            var titles = sheet.createRow(0);
            for (int i = 0; i < HEADER.size(); i++) {
                titles.createCell(i).setCellValue(HEADER.get(i));
            }
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));
            for (int index = 0; index < rows.size(); index++) {
                var target = sheet.createRow(index + 1);
                var values = values(rows.get(index));
                for (int i = 0; i < values.size(); i++) {
                    var cell = target.createCell(i);
                    switch (values.get(i)) {
                        case LocalDate date -> {
                            if (date.isBefore(LocalDate.of(1900, 1, 1))) {
                                cell.setCellValue(date.toString());
                            } else {
                                cell.setCellValue(date);
                                cell.setCellStyle(dateStyle);
                            }
                        }
                        case Number n -> cell.setCellValue(n.doubleValue());
                        case Boolean b -> cell.setCellValue(b.booleanValue());
                        case String text -> cell.setCellValue(text);
                        default -> throw new IllegalStateException("Unsupported attendance cell type");
                    }
                }
            }
            sheet.createFreezePane(0, 1);
            workbook.write(output);
            return output.toByteArray();
        }
    }

    private static List<Object> values(AttendanceDto.Daily row) {
        return List.of(row.workDate(), row.employeeId().toString(), row.employeeCode(), row.employeeFullName(),
                row.workedMinutes(), row.lateMinutes(), row.earlyLeaveMinutes(), row.absentCount(), row.missingOut(), row.holiday());
    }
}