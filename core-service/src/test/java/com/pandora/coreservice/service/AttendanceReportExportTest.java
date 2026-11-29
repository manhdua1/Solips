package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.AttendanceDto;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AttendanceReportExportTest {
    private final AttendanceDto.Daily row = new AttendanceDto.Daily(UUID.randomUUID(), UUID.randomUUID(),
            " =formula", "A, \"B\"\nC", LocalDate.of(2026, 11, 29), 400, 5, 3, 0, true, false, Instant.EPOCH);

    @Test
    void csvNeutralizesFormulaAndEscapesDelimiterQuotesAndNewlines() {
        var csv = new String(AttendanceReportExport.csv(List.of(row)), StandardCharsets.UTF_8);
        assertTrue(csv.contains(",\"' =formula\",\"A, \"\"B\"\"\nC\",400,5,3,0,true,false\r\n"));
    }

    @Test
    void xlsxRoundTripsAsRealWorkbookWithTypedCellsAndLiteralStrings() throws Exception {
        var data = AttendanceReportExport.xlsx(List.of(row));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(data))) {
            var cells = workbook.getSheetAt(0).getRow(1);
            assertTrue(DateUtil.isCellDateFormatted(cells.getCell(0)));
            assertEquals(row.workDate(), cells.getCell(0).getLocalDateTimeCellValue().toLocalDate());
            assertEquals(CellType.STRING, cells.getCell(2).getCellType());
            assertEquals(row.employeeCode(), cells.getCell(2).getStringCellValue());
            assertEquals(row.employeeFullName(), cells.getCell(3).getStringCellValue());
            assertEquals(CellType.NUMERIC, cells.getCell(4).getCellType());
            assertEquals(row.workedMinutes(), cells.getCell(4).getNumericCellValue());
            assertEquals(CellType.BOOLEAN, cells.getCell(8).getCellType());
            assertTrue(cells.getCell(8).getBooleanCellValue());
        }
    }
}