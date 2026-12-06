package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.AttendanceDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AttendanceReportService {
    private static final int ROW_LIMIT = 10_000;
    private final AttendanceHistoryService history;

    public Day dashboard(LocalDate date, UUID employeeId) {
        var rows = history.reportRows(employeeId, date, date, ROW_LIMIT);
        return new Day(date, totals(rows), rows);
    }

    public Month month(YearMonth month, UUID employeeId) {
        var rows = history.reportRows(employeeId, month.atDay(1), month.atEndOfMonth(), ROW_LIMIT);
        return new Month(month, totals(rows), rows);
    }

    private static Totals totals(List<AttendanceDto.Daily> rows) {
        long worked = 0, late = 0, early = 0, absent = 0, missing = 0, holiday = 0;
        for (var row : rows) {
            worked += row.workedMinutes();
            late += row.lateMinutes();
            early += row.earlyLeaveMinutes();
            absent += row.absentCount();
            missing += row.missingOut() ? 1 : 0;
            holiday += row.holiday() ? 1 : 0;
        }
        return new Totals(rows.size(), worked, late, early, absent, missing, holiday);
    }

    public record Totals(int employeeDays, long workedMinutes, long lateMinutes, long earlyLeaveMinutes,
                         long absentCount, long missingOutDays, long holidayDays) {}
    public record Day(LocalDate date, Totals totals, List<AttendanceDto.Daily> rows) {}
    public record Month(YearMonth month, Totals totals, List<AttendanceDto.Daily> rows) {}
}