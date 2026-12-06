package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.AssignmentRequest;
import com.pandora.coreservice.dto.AssignmentResponse;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.entity.*;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.ShiftAssignmentRepository;
import com.pandora.coreservice.repo.ShiftRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ShiftAssignmentService {
    private final ShiftAssignmentRepository assignments;
    private final EmployeeRepository employees;
    private final ShiftRepository shifts;
    private final Clock attendanceClock;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssignmentResponse create(AssignmentRequest request) {
        if (request.employeeId() == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        ShiftAssignment assignment = new ShiftAssignment();
        Instant now = apply(assignment, request, request.employeeId());
        return response(assignments.save(assignment), now);
    }

    public PageResponse<AssignmentResponse> list(int page, int size, UUID employeeId, LocalDate date,
                                                 LocalDate fromDate, LocalDate toDate) {
        if (date != null) {
            fromDate = toDate = date;
        }
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        Instant now = attendanceClock.instant();
        return AttendancePages.response(assignments.findSchedule(employeeId, fromDate, toDate,
                AttendancePages.request(page, size, "assignmentDate", "id")), row -> response(row, now));
    }

    public AssignmentResponse get(UUID id) {
        ShiftAssignment assignment = assignments.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        return response(assignment, attendanceClock.instant());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssignmentResponse update(UUID id, AssignmentRequest request) {
        ShiftAssignment assignment = forUpdate(id);
        requireMutable(assignment, attendanceClock.instant());
        UUID employeeId = request.employeeId() == null ? assignment.getEmployee().getId() : request.employeeId();
        Instant now = apply(assignment, request, employeeId);
        return response(assignment, now);
    }

    @Transactional
    public void cancel(UUID id) {
        ShiftAssignment assignment = forUpdate(id);
        requireMutable(assignment, attendanceClock.instant());
        assignment.setStatus(AssignmentStatus.CANCELLED);
    }

    private ShiftAssignment forUpdate(UUID id) {
        return assignments.findForUpdateById(id).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private Instant apply(ShiftAssignment assignment, AssignmentRequest request, UUID employeeId) {
        // Serialize additions to an employee's schedule, including cross-date window overlaps.
        Employee employee = employees.findActiveByIdForUpdate(employeeId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        if (employee.getStatus() != EmployeeStatus.ACTIVE) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        Shift shift = shifts.findForReferenceByIdAndDeletedAtIsNull(request.shiftId())
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        ShiftType period = shift.getShiftType();
        if (request.period() != null && request.period() != period) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        LocalDate date = request.assignmentDate();
        Instant now = attendanceClock.instant();
        if (date.isBefore(LocalDate.ofInstant(now, attendanceClock.getZone())) || date.getYear() > 9999) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        Instant start = date.atTime(shift.getScheduledStartTime()).atZone(attendanceClock.getZone()).toInstant()
                .minus(shift.getWindowBeforeMinutes(), ChronoUnit.MINUTES);
        Instant end = date.atTime(shift.getScheduledEndTime()).atZone(attendanceClock.getZone()).toInstant()
                .plus(shift.getWindowAfterMinutes(), ChronoUnit.MINUTES);
        if (end.atOffset(ZoneOffset.UTC).getYear() > 9999) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        if (!now.isBefore(start)) {
            throw new AppException(ErrorCode.ASSIGNMENT_FROZEN);
        }
        if (assignments.countConflicts(employeeId, AssignmentStatus.ASSIGNED, date, period, start, end,
                assignment.getId()) > 0) {
            throw new AppException(ErrorCode.DUPLICATE_RESOURCE);
        }
        now = attendanceClock.instant();
        if (assignment.getId() != null) {
            requireMutable(assignment, now);
        }
        if (date.isBefore(LocalDate.ofInstant(now, attendanceClock.getZone()))) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        if (!now.isBefore(start)) {
            throw new AppException(ErrorCode.ASSIGNMENT_FROZEN);
        }

        assignment.setEmployee(employee);
        assignment.setEmployeeCode(employee.getCode());
        assignment.setEmployeeName(employee.getFullName());
        assignment.setShift(shift);
        assignment.setShiftName(shift.getName());
        assignment.setAssignmentDate(date);
        assignment.setPeriod(period);
        assignment.setSnapshotStartTime(shift.getScheduledStartTime());
        assignment.setSnapshotEndTime(shift.getScheduledEndTime());
        assignment.setSnapshotGraceSeconds(shift.getGraceMinutes() * 60);
        assignment.setWindowStartUtc(start);
        assignment.setWindowEndUtc(end);
        return now;
    }

    private static void requireMutable(ShiftAssignment assignment, Instant now) {
        if (assignment.getStatus() == AssignmentStatus.CANCELLED) {
            throw new AppException(ErrorCode.ASSIGNMENT_CANCELLED);
        }
        if (frozen(assignment, now)) {
            throw new AppException(ErrorCode.ASSIGNMENT_FROZEN);
        }
    }

    private static boolean frozen(ShiftAssignment assignment, Instant now) {
        return !now.isBefore(assignment.getWindowStartUtc());
    }

    private static AssignmentResponse response(ShiftAssignment row, Instant now) {
        return new AssignmentResponse(row.getId(), row.getEmployee().getId(), row.getEmployeeCode(),
                row.getEmployeeName(), row.getShift().getId(), row.getShiftName(), row.getAssignmentDate(),
                row.getPeriod(), row.getStatus(), row.getSnapshotStartTime(), row.getSnapshotEndTime(),
                row.getSnapshotGraceSeconds(), row.getWindowStartUtc(), row.getWindowEndUtc(), frozen(row, now));
    }
}