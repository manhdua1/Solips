package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.CorrectionDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.entity.AttendanceCorrection;
import com.pandora.coreservice.entity.AttendanceCorrectionDecision;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.ShiftAssignment;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.AttendanceCorrectionDecisionRepository;
import com.pandora.coreservice.repo.AttendanceCorrectionRepository;
import com.pandora.coreservice.repo.DepartmentRepository;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.ShiftAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.pandora.coreservice.entity.AssignmentStatus.ASSIGNED;
import static com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome.APPROVED;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AttendanceCorrectionService {
    private final AttendanceAccountService accounts;
    private final ShiftAssignmentRepository assignments;
    private final EmployeeRepository employees;
    private final DepartmentRepository departments;
    private final AttendanceCorrectionRepository corrections;
    private final AttendanceCorrectionDecisionRepository decisions;
    private final Clock attendanceClock;

    public PageResponse<CorrectionDto.EligibleAssignment> closedAssignments(UUID userId, int page, int size) {
        var employee = accounts.requireEmployee(userId, Role.Employee, false);
        var rows = assignments.findByEmployeeIdAndStatusAndWindowEndUtcBefore(employee.getId(), ASSIGNED,
                attendanceClock.instant(), AttendancePages.request(page, size, "assignmentDate", "id"));
        return AttendancePages.response(rows, row -> new CorrectionDto.EligibleAssignment(row.getId(),
                row.getAssignmentDate(), row.getShiftName(), row.getWindowStartUtc(), row.getWindowEndUtc()));
    }

    public PageResponse<CorrectionDto.Correction> own(UUID userId, int page, int size) {
        var employee = accounts.requireEmployee(userId, Role.Employee, false);
        return views(corrections.findByAssignmentEmployeeId(employee.getId(),
                AttendancePages.request(page, size, "submittedAt", "id")));
    }

    public PageResponse<CorrectionDto.Correction> managed(UUID userId, int page, int size) {
        var manager = accounts.requireEmployee(userId, Role.Manager, false);
        return views(corrections.findManaged(manager.getId(), userId,
                AttendancePages.request(page, size, "submittedAt", "id")));
    }

    @Transactional
    public CorrectionDto.Correction submit(UUID userId, CorrectionDto.Submit request) {
        var employee = accounts.requireEmployee(userId, Role.Employee, true);
        // Serialize submissions for an assignment, including the check for a pending or approved request.
        var assignment = assignments.findForUpdateById(request.assignmentId())
                .filter(row -> employee.getId().equals(row.getEmployee().getId()))
                .orElseThrow(AttendanceCorrectionService::notFound);
        var now = attendanceClock.instant();
        validateProposal(corrections, assignment, now, request.checkIn(), request.checkOut());
        return view(corrections.save(new AttendanceCorrection(assignment, userId, now.truncatedTo(ChronoUnit.MICROS),
            request.checkIn(), request.checkOut(), request.reason().strip())), null);
        }

        // Both submitters hold the assignment write lock before checking for blocking corrections.
        static void validateProposal(AttendanceCorrectionRepository corrections, ShiftAssignment assignment,
                                     Instant now, Instant checkIn, Instant checkOut) {
        if (assignment.getStatus() != ASSIGNED || !now.isAfter(assignment.getWindowEndUtc())) {
            throw conflict();
        }
        if (checkIn.getNano() % 1000 != 0 || checkOut.getNano() % 1000 != 0 || !checkIn.isBefore(checkOut)
            || checkIn.isBefore(assignment.getWindowStartUtc()) || checkOut.isAfter(assignment.getWindowEndUtc())) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        if (!corrections.findBlocking(assignment.getId(), APPROVED).isEmpty()) {
            throw conflict();
        }
    }

    @Transactional
    public CorrectionDto.Correction review(UUID userId, UUID id, CorrectionDto.Review request) {
        var manager = accounts.requireEmployee(userId, Role.Manager, true);
        var correction = corrections.findForUpdateById(id).orElseThrow(AttendanceCorrectionService::notFound);
        UUID employeeId = correction.getAssignment().getEmployee().getId();
        if (userId.equals(correction.getSubmittedBy()) || manager.getId().equals(employeeId)) {
            throw notFound();
        }
        var employee = employees.findActiveByIdForReference(employeeId)
                .orElseThrow(AttendanceCorrectionService::notFound);
        if (employee.getDepartment() == null) {
            throw notFound();
        }
        var department = departments.findActiveByIdForReference(employee.getDepartment().getId())
                .filter(row -> row.getManager() != null && manager.getId().equals(row.getManager().getId()))
                .orElseThrow(AttendanceCorrectionService::notFound);
        if (decisions.existsById(id)) {
            throw conflict();
        }
        var decision = decisions.save(new AttendanceCorrectionDecision(correction, request.outcome(), userId,
                department.getId(), attendanceClock.instant().truncatedTo(ChronoUnit.MICROS), request.reason().strip()));
        return view(correction, decision);
    }

    private PageResponse<CorrectionDto.Correction> views(Page<AttendanceCorrection> page) {
        if (page.isEmpty()) {
            return AttendancePages.response(page, row -> view(row, null));
        }
        var byId = decisions.findByIdIn(page.getContent().stream().map(AttendanceCorrection::getId).toList())
                .stream().collect(Collectors.toMap(AttendanceCorrectionDecision::getId, Function.identity()));
        return AttendancePages.response(page, row -> view(row, byId.get(row.getId())));
    }

    private static CorrectionDto.Correction view(AttendanceCorrection row, AttendanceCorrectionDecision decision) {
        var assignment = row.getAssignment();
        return new CorrectionDto.Correction(row.getId(), assignment.getId(), assignment.getEmployee().getId(),
                assignment.getAssignmentDate(), row.getCheckIn(), row.getCheckOut(), row.getReason(),
                row.getSubmittedBy(), row.getSubmittedDevice() == null ? null : row.getSubmittedDevice().getId(),
                row.getSubmittedAt(), decision == null ? "PENDING" : decision.getOutcome().name(),
                decision == null ? null : new CorrectionDto.Decision(decision.getReviewedBy(), decision.getDepartmentId(),
                        decision.getReviewedAt(), decision.getReason()));
    }

    private static AppException notFound() {
        return new AppException(ErrorCode.RESOURCE_NOT_FOUND);
    }

    private static AppException conflict() {
        return new AppException(ErrorCode.CORRECTION_CONFLICT);
    }
}