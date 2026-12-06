package com.pandora.coreservice.service;

import com.pandora.coreservice.entity.Employee;
import com.pandora.coreservice.entity.Holiday;
import com.pandora.coreservice.entity.ShiftAssignment;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.repo.AttendanceCorrectionDecisionRepository;
import com.pandora.coreservice.repo.AttendanceLogRepository;
import com.pandora.coreservice.repo.HolidayRepository;
import com.pandora.coreservice.repo.ShiftAssignmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

import java.time.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.pandora.coreservice.entity.AssignmentStatus.ASSIGNED;
import static com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome.APPROVED;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AttendanceHistoryServiceTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final LocalDate DATE = LocalDate.of(2026, 11, 24);
    private static final Instant NOW = at("2026-11-25T00:00:00");
    private final ShiftAssignmentRepository assignments = mock(ShiftAssignmentRepository.class);
    private final AttendanceLogRepository logs = mock(AttendanceLogRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
        private final AttendanceAccountService accounts = mock(AttendanceAccountService.class);
        private final AttendanceCorrectionDecisionRepository decisions = mock(AttendanceCorrectionDecisionRepository.class);
    private final AttendanceHistoryService history = new AttendanceHistoryService(assignments, logs, holidays,
            Clock.fixed(NOW, ZONE), accounts, decisions);

    @Test
    void usesFirstAndLastValidScansAndInclusiveGrace() {
        var shift = shift(new Employee(), 8, 12);
        var totals = DailyAttendanceCalculator.shift(shift, List.of(at("2026-11-24T11:50:00"),
                at("2026-11-24T06:59:59"), at("2026-11-24T08:05:00"), at("2026-11-24T09:00:00"),
                at("2026-11-24T13:00:01")), ZONE, false);
        assertEquals(new DailyAttendanceCalculator.Totals(225, 0, 10, 0, false), totals);
    }

    @Test
    void flagsSingleScanAndNeverCountsUnassignedTime() {
        var shift = shift(new Employee(), 8, 12);
        assertEquals(new DailyAttendanceCalculator.Totals(0, 6, 0, 0, true), DailyAttendanceCalculator.shift(
                shift, List.of(at("2026-11-24T08:06:00")), ZONE, false));
        assertEquals(new DailyAttendanceCalculator.Totals(0, 0, 0, 1, false),
                DailyAttendanceCalculator.shift(shift, List.of(), ZONE, false));
    }

    @Test
    void aggregatesBothShiftsAndHolidayWaivesOnlyAbsence() {
        Employee employee = new Employee();
        employee.setId(UUID.randomUUID());
        var morning = shift(employee, 8, 12);
        var afternoon = shift(employee, 14, 18);
        when(assignments.findDailyAnchors(eq(ASSIGNED), eq(DATE.plusDays(1)), eq(NOW), eq(employee.getId()),
                eq(DATE), eq(DATE), any())).thenReturn(new PageImpl<>(List.of(morning)));
        when(assignments.findDailyAnchor(ASSIGNED, DATE.plusDays(1), NOW, morning.getId()))
                .thenReturn(Optional.of(morning));
        when(assignments.findDailyShifts(List.of(morning.getId()), ASSIGNED)).thenReturn(List.of(morning, afternoon));
        when(logs.findScanTimes(List.of(morning.getId(), afternoon.getId()))).thenReturn(List.of(
                scan(morning, "2026-11-24T08:00:00"), scan(morning, "2026-11-24T12:00:00")));
        var day = history.daily(0, 20, employee.getId(), DATE, DATE.plusDays(1), DATE.minusDays(1)).getContent().getFirst();
        assertEquals(morning.getId(), day.id());
        assertEquals(240, day.workedMinutes());
        assertEquals(1, day.absentCount());
        Holiday holiday = new Holiday();
        holiday.setHolidayDate(DATE);
        when(holidays.findByHolidayDateIn(List.of(DATE))).thenReturn(List.of(holiday));
        var holidayDay = history.daily(morning.getId());
        assertEquals(0, holidayDay.absentCount());
        assertEquals(240, holidayDay.workedMinutes());
        assertTrue(holidayDay.holiday());
    }

    @Test
    void rejectsReversedRangesBeforeQuerying() {
        assertThrows(AppException.class, () -> history.daily(0, 20, null, null, DATE, DATE.minusDays(1)));
        assertThrows(AppException.class, () -> history.logs(0, 20, null, null, null, NOW, NOW.minusSeconds(1)));
        verifyNoInteractions(assignments, logs);
    }

    @Test
    void ownHistoryUsesLinkedEmployeeAndOnlyApprovedTimesReplaceRawScans() {
        var userId = UUID.randomUUID();
        var employee = new Employee();
        employee.setId(UUID.randomUUID());
        var shift = shift(employee, 8, 12);
        var ids = List.of(shift.getId());
        when(accounts.requireEmployee(userId, null, false)).thenReturn(employee);
        when(assignments.findDailyAnchors(eq(ASSIGNED), eq(DATE.plusDays(1)), eq(NOW), eq(employee.getId()),
                isNull(), isNull(), any())).thenReturn(new PageImpl<>(List.of(shift)));
        when(assignments.findDailyShifts(ids, ASSIGNED)).thenReturn(List.of(shift));
        when(logs.findScanTimes(ids)).thenReturn(List.of(scan(shift, "2026-11-24T08:30:00")));
        var original = history.ownDaily(userId, 0, 20, null, null, null).getContent().getFirst();
        assertTrue(original.missingOut());
        assertEquals(30, original.lateMinutes());

        when(decisions.findEffectiveTimes(ids, APPROVED)).thenReturn(List.of(
                new AttendanceCorrectionDecisionRepository.EffectiveTimes() {
                    public UUID getAssignmentId() { return shift.getId(); }
                    public Instant getCheckIn() { return at("2026-11-24T09:00:00"); }
                    public Instant getCheckOut() { return at("2026-11-24T12:00:00"); }
                }));
        var effective = history.ownDaily(userId, 0, 20, null, null, null).getContent().getFirst();
        assertEquals(180, effective.workedMinutes());
        assertEquals(60, effective.lateMinutes());
        assertFalse(effective.missingOut());
        verify(decisions, times(2)).findEffectiveTimes(ids, APPROVED);
        verify(logs, times(2)).findScanTimes(ids);
        verifyNoMoreInteractions(logs);
    }

    @Test
    void reportsUseExactlyTheSameEffectiveRowsAndMonthBoundaries() {
        var employee = new Employee();
        employee.setId(UUID.randomUUID());
        var shift = shift(employee, 8, 12);
        shift.setEmployeeCode("001");
        shift.setEmployeeName("Employee");
        var ids = List.of(shift.getId());
        var month = YearMonth.from(DATE);
        for (var dates : List.of(List.of(DATE, DATE), List.of(month.atDay(1), month.atEndOfMonth()))) {
            when(assignments.findDailyAnchors(eq(ASSIGNED), eq(DATE.plusDays(1)), eq(NOW), eq(employee.getId()),
                    eq(dates.getFirst()), eq(dates.getLast()), any())).thenReturn(new PageImpl<>(List.of(shift)));
        }
        when(assignments.findDailyShifts(ids, ASSIGNED)).thenReturn(List.of(shift));
        when(logs.findScanTimes(ids)).thenReturn(List.of(scan(shift, "2026-11-24T08:30:00")));
        var reports = new AttendanceReportService(history);
        assertEquals(1, reports.dashboard(DATE, employee.getId()).totals().missingOutDays());

        var approved = mock(AttendanceCorrectionDecisionRepository.EffectiveTimes.class);
        when(approved.getAssignmentId()).thenReturn(shift.getId());
        when(approved.getCheckIn()).thenReturn(at("2026-11-24T09:00:00"));
        when(approved.getCheckOut()).thenReturn(at("2026-11-24T12:00:00"));
        when(decisions.findEffectiveTimes(ids, APPROVED)).thenReturn(List.of(approved));
        var day = reports.dashboard(DATE, employee.getId());
        var table = reports.month(month, employee.getId());
        assertEquals(day.rows(), table.rows());
        assertEquals(new AttendanceReportService.Totals(1, 180, 60, 0, 0, 0, 0), table.totals());
    }

    private static ShiftAssignment shift(Employee employee, int start, int end) {
        var shift = new ShiftAssignment();
        shift.setId(UUID.randomUUID());
        shift.setEmployee(employee);
        shift.setAssignmentDate(DATE);
        shift.setSnapshotStartTime(LocalTime.of(start, 0));
        shift.setSnapshotEndTime(LocalTime.of(end, 0));
        shift.setSnapshotGraceSeconds(300);
        shift.setWindowStartUtc(DATE.atTime(start - 1, 0).atZone(ZONE).toInstant());
        shift.setWindowEndUtc(DATE.atTime(end + 1, 0).atZone(ZONE).toInstant());
        return shift;
    }

    private static AttendanceLogRepository.ScanTimeSource scan(ShiftAssignment shift, String time) {
        return new AttendanceLogRepository.ScanTimeSource() {
            public UUID getAssignmentId() { return shift.getId(); }
            public Instant getScanTime() { return at(time); }
        };
    }

    private static Instant at(String local) {
        return LocalDateTime.parse(local).atZone(ZONE).toInstant();
    }
}