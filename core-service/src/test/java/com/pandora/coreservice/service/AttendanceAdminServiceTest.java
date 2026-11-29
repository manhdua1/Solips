package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.AssignmentRequest;
import com.pandora.coreservice.dto.HolidayRequest;
import com.pandora.coreservice.dto.ShiftRequest;
import com.pandora.coreservice.entity.*;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.*;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.time.*;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AttendanceAdminServiceTest {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Instant NOW = Instant.parse("2026-11-29T18:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-11-30");
    private static final LocalTime EIGHT = LocalTime.of(8, 0);
    private static final LocalTime NOON = LocalTime.NOON;
    private static final UUID EMPLOYEE = UUID.randomUUID();
    private static final UUID SHIFT = UUID.randomUUID();
    private static final UUID ASSIGNMENT = UUID.randomUUID();
    private final ShiftRepository shifts = mock(ShiftRepository.class);
    private final ShiftAssignmentRepository assignments = mock(ShiftAssignmentRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final Clock clock = Clock.fixed(NOW, VN);
    private final ShiftService shiftService = new ShiftService(shifts, clock);
    private final ShiftAssignmentService assignmentService = new ShiftAssignmentService(assignments, employees, shifts, clock);
    private final HolidayService holidayService = new HolidayService(holidays, clock);

    @Test
    void shiftDefaultsAndPartialMinutesUpdate() {
        when(shifts.save(any())).thenAnswer(call -> call.getArgument(0));
        var created = shiftService.create(shiftRequest(EIGHT, NOON, null));
        assertEquals(5, created.graceMinutes());
        assertEquals(60, created.windowBeforeMinutes());
        assertEquals(60, created.windowAfterMinutes());

        Shift shift = shift();
        shift.setWindowAfterMinutes(0);
        when(shifts.findForUpdateByIdAndDeletedAtIsNull(SHIFT)).thenReturn(Optional.of(shift));
        var updated = shiftService.update(SHIFT, shiftRequest(EIGHT, NOON, 12));
        assertEquals(12, updated.graceMinutes());
        assertEquals(60, updated.windowBeforeMinutes());
        assertEquals(0, updated.windowAfterMinutes());
    }

    @Test
    void rejectsOvernightAndGraceEqualToDuration() {
        assertError(ErrorCode.INVALID_REQUEST, () -> shiftService.create(shiftRequest(NOON, EIGHT, 0)));
        assertError(ErrorCode.INVALID_REQUEST, () -> shiftService.create(shiftRequest(EIGHT, EIGHT.plusMinutes(5), null)));
        verifyNoInteractions(shifts);
    }

    @Test
    void shiftSoftDeleteAndStablePage() {
        Shift shift = shift();
        when(shifts.findForUpdateByIdAndDeletedAtIsNull(SHIFT)).thenReturn(Optional.of(shift));
        shiftService.delete(SHIFT);
        assertEquals(NOW, shift.getDeletedAt());
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> shiftService.get(SHIFT));
        var pageable = PageRequest.of(2, 10, Sort.by("id"));
        when(shifts.findByDeletedAtIsNull(pageable)).thenReturn(Page.empty(pageable));
        assertEquals(2, shiftService.list(2, 10).getPage());
        assertError(ErrorCode.INVALID_REQUEST, () -> shiftService.list(0, 101));
    }

    @Test
    void capturesImmutableShiftAndEmployeeSnapshotsWithUtcBoundariesAcrossMidnight() {
        Shift shift = shift();
        shift.setScheduledStartTime(LocalTime.of(0, 30));
        shift.setScheduledEndTime(LocalTime.of(4, 0));
        Employee employee = employee(EmployeeStatus.ACTIVE);
        stubReferences(shift, employee);
        when(assignments.save(any())).thenAnswer(call -> {
            ShiftAssignment row = call.getArgument(0);
            row.setId(ASSIGNMENT);
            return row;
        });
        var created = assignmentService.create(request(EMPLOYEE, TODAY.plusDays(1), null));
        assertEquals(Instant.parse("2026-11-30T16:30:00Z"), created.windowStartUtc());
        assertEquals(Instant.parse("2026-11-30T22:00:00Z"), created.windowEndUtc());
        assertEquals(300, created.snapshotGraceSeconds());
        assertEquals(ShiftType.MORNING, created.period());
        assertEquals(AssignmentStatus.ASSIGNED, created.status());
        assertFalse(created.frozen());
        shift.setName("Edited shift");
        shift.setScheduledStartTime(EIGHT);
        employee.setFullName("Edited employee");
        var persisted = org.mockito.ArgumentCaptor.forClass(ShiftAssignment.class);
        verify(assignments).save(persisted.capture());
        when(assignments.findById(ASSIGNMENT)).thenReturn(Optional.of(persisted.getValue()));
        assertEquals(created, assignmentService.get(ASSIGNMENT));
    }

    @Test
    void rejectsMissingEmployeeInactiveEmployeePeriodMismatchAndPastDate() {
        assertError(ErrorCode.INVALID_REQUEST, () -> assignmentService.create(request(null, TODAY, null)));
        stubReferences(shift(), employee(EmployeeStatus.INACTIVE));
        assertError(ErrorCode.INVALID_REQUEST, () -> assignmentService.create(request(EMPLOYEE, TODAY, null)));
        stubReferences(shift(), employee(EmployeeStatus.ACTIVE));
        assertError(ErrorCode.INVALID_REQUEST, () -> assignmentService.create(request(EMPLOYEE, TODAY, ShiftType.AFTERNOON)));
        assertError(ErrorCode.INVALID_REQUEST, () -> assignmentService.create(request(EMPLOYEE, TODAY.minusDays(1), null)));
        verify(assignments, never()).save(any());
    }

    @Test
    void conflictCheckUsesActiveStatusExactPeriodAndAbsoluteWindow() {
        stubReferences(shift(), employee(EmployeeStatus.ACTIVE));
        Instant start = Instant.parse("2026-11-30T00:00:00Z");
        Instant end = Instant.parse("2026-11-30T06:00:00Z");
        when(assignments.countConflicts(EMPLOYEE, AssignmentStatus.ASSIGNED, TODAY, ShiftType.MORNING, start, end, null))
                .thenReturn(1L);
        assertError(ErrorCode.DUPLICATE_RESOURCE, () -> assignmentService.create(request(EMPLOYEE, TODAY, null)));
        var order = inOrder(employees, assignments);
        order.verify(employees).findActiveByIdForUpdate(EMPLOYEE);
        order.verify(assignments).countConflicts(EMPLOYEE, AssignmentStatus.ASSIGNED, TODAY, ShiftType.MORNING, start, end, null);
        verify(assignments, never()).save(any());
    }

    @Test
    void assignmentFreezesAtExactWindowStartForCreateUpdateDeleteAndReads() {
        var service = new ShiftAssignmentService(assignments, employees, shifts,
                Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"), VN));
        stubReferences(shift(), employee(EmployeeStatus.ACTIVE));
        ShiftAssignment row = assignment();
        when(assignments.findForUpdateById(ASSIGNMENT)).thenReturn(Optional.of(row));
        when(assignments.findById(ASSIGNMENT)).thenReturn(Optional.of(row));
        assertError(ErrorCode.ASSIGNMENT_FROZEN, () -> service.create(request(EMPLOYEE, TODAY, null)));
        assertError(ErrorCode.ASSIGNMENT_FROZEN, () -> service.update(ASSIGNMENT, request(null, TODAY.plusDays(1), null)));
        assertError(ErrorCode.ASSIGNMENT_FROZEN, () -> service.cancel(ASSIGNMENT));
        assertTrue(service.get(ASSIGNMENT).frozen());
    }

    @Test
    void updateRetainsEmployeeExcludesSelfAndCancellationKeepsHistory() {
        Shift shift = shift();
        shift.setShiftType(ShiftType.AFTERNOON);
        stubReferences(shift, employee(EmployeeStatus.ACTIVE));
        ShiftAssignment row = assignment();
        when(assignments.findForUpdateById(ASSIGNMENT)).thenReturn(Optional.of(row));
        when(assignments.findById(ASSIGNMENT)).thenReturn(Optional.of(row));
        var updated = assignmentService.update(ASSIGNMENT, request(null, TODAY.plusDays(1), null));
        assertEquals(EMPLOYEE, updated.employeeId());
        assertEquals(ShiftType.AFTERNOON, updated.period());
        verify(assignments).countConflicts(eq(EMPLOYEE), eq(AssignmentStatus.ASSIGNED), eq(TODAY.plusDays(1)),
                eq(ShiftType.AFTERNOON), any(), any(), eq(ASSIGNMENT));
        assignmentService.cancel(ASSIGNMENT);
        assertEquals(AssignmentStatus.CANCELLED, assignmentService.get(ASSIGNMENT).status());
        assertError(ErrorCode.ASSIGNMENT_CANCELLED, () -> assignmentService.update(ASSIGNMENT, request(null, TODAY, null)));
        verify(assignments, never()).delete(any());
    }

    @Test
    void exactAssignmentDateOverridesRangeAndPagingHasUniqueTieBreak() {
        var pageable = PageRequest.of(0, 20, Sort.by("assignmentDate", "id"));
        when(assignments.findSchedule(EMPLOYEE, TODAY, TODAY, pageable)).thenReturn(Page.empty(pageable));
        assertEquals(20, assignmentService.list(0, 20, EMPLOYEE, TODAY, TODAY.plusDays(1), TODAY.minusDays(1)).getSize());
        assertError(ErrorCode.INVALID_REQUEST,
                () -> assignmentService.list(0, 20, EMPLOYEE, null, TODAY.plusDays(1), TODAY.minusDays(1)));
    }

    @Test
    void holidayRequiresTomorrowInVietnamAndProtectsTodayFromMutation() {
        UUID id = UUID.randomUUID();
        Holiday holiday = new Holiday();
        holiday.setHolidayDate(TODAY);
        when(holidays.findForUpdateById(id)).thenReturn(Optional.of(holiday));
        when(holidays.save(any())).thenAnswer(call -> call.getArgument(0));
        HolidayRequest future = new HolidayRequest(TODAY.plusDays(1), "Company holiday", null);
        assertError(ErrorCode.INVALID_REQUEST, () -> holidayService.create(new HolidayRequest(TODAY, "Today", null)));
        assertError(ErrorCode.HOLIDAY_FROZEN, () -> holidayService.update(id, future));
        assertError(ErrorCode.HOLIDAY_FROZEN, () -> holidayService.delete(id));
        assertEquals(NOW, holidayService.create(future).createdAt());
        holiday.setHolidayDate(TODAY.plusDays(1));
        holiday.setCreatedAt(NOW.minusSeconds(1));
        assertEquals(NOW.minusSeconds(1), holidayService.update(id, future).createdAt());
        holidayService.delete(id);
        verify(holidays).delete(holiday);
    }

    @Test
    void holidayYearIsInclusiveAndSupports9999() {
        var pageable = PageRequest.of(0, 20, Sort.by("holidayDate", "id"));
        when(holidays.findByHolidayDateBetween(LocalDate.of(9999, 1, 1), LocalDate.of(9999, 12, 31), pageable))
                .thenReturn(Page.empty(pageable));
        assertEquals(0, holidayService.list(0, 20, 9999).getTotalElements());
        assertError(ErrorCode.INVALID_REQUEST, () -> holidayService.list(0, 20, 1969));
    }

    private void stubReferences(Shift shift, Employee employee) {
        when(shifts.findForReferenceByIdAndDeletedAtIsNull(SHIFT)).thenReturn(Optional.of(shift));
        when(employees.findActiveByIdForUpdate(EMPLOYEE)).thenReturn(Optional.of(employee));
    }

    private static ShiftRequest shiftRequest(LocalTime start, LocalTime end, Integer grace) {
        return new ShiftRequest("Morning", ShiftType.MORNING, start, end, grace, null, null);
    }

    private static AssignmentRequest request(UUID employeeId, LocalDate date, ShiftType period) {
        return new AssignmentRequest(employeeId, SHIFT, date, period);
    }

    private static Employee employee(EmployeeStatus status) {
        return new Employee(EMPLOYEE, "E001", "Employee", "staff@example.test", null, status, null);
    }

    private static Shift shift() {
        Shift shift = new Shift();
        shift.setId(SHIFT);
        shift.setName("Morning");
        shift.setShiftType(ShiftType.MORNING);
        shift.setScheduledStartTime(EIGHT);
        shift.setScheduledEndTime(NOON);
        return shift;
    }

    private static ShiftAssignment assignment() {
        ShiftAssignment row = new ShiftAssignment();
        row.setId(ASSIGNMENT);
        row.setEmployee(employee(EmployeeStatus.ACTIVE));
        row.setShift(shift());
        row.setWindowStartUtc(Instant.parse("2026-11-30T00:00:00Z"));
        return row;
    }

    private static void assertError(ErrorCode expected, org.junit.jupiter.api.function.Executable action) {
        assertEquals(expected, assertThrows(AppException.class, action).getErrorCode());
    }
}