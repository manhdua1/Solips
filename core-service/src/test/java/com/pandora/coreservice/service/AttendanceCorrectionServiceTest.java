package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.CorrectionDto;
import com.pandora.coreservice.entity.*;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome.APPROVED;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AttendanceCorrectionServiceTest {
    private static final Instant IN = Instant.parse("2026-11-24T01:00:00Z");
    private static final Instant OUT = Instant.parse("2026-11-24T05:00:00Z");
    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");
    private final UUID userId = UUID.randomUUID();
    private final UUID managerUserId = UUID.randomUUID();
    private final UUID correctionId = UUID.randomUUID();
    private final Employee employee = employee();
    private final Employee manager = employee();
    private final Department department = new Department();
    private final ShiftAssignment assignment = new ShiftAssignment();
    private final AttendanceAccountService accounts = mock(AttendanceAccountService.class);
    private final ShiftAssignmentRepository assignments = mock(ShiftAssignmentRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final DepartmentRepository departments = mock(DepartmentRepository.class);
    private final AttendanceCorrectionRepository corrections = mock(AttendanceCorrectionRepository.class);
    private final AttendanceCorrectionDecisionRepository decisions = mock(AttendanceCorrectionDecisionRepository.class);
    private final AttendanceCorrectionService service = new AttendanceCorrectionService(accounts, assignments, employees,
            departments, corrections, decisions, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setup() {
        department.setId(UUID.randomUUID());
        department.setManager(manager);
        employee.setDepartment(department);
        assignment.setId(UUID.randomUUID());
        assignment.setEmployee(employee);
        assignment.setAssignmentDate(LocalDate.of(2026, 11, 24));
        assignment.setWindowStartUtc(IN);
        assignment.setWindowEndUtc(OUT);
    }

    @Test
    void submissionAppendsPendingAuditWithServerActorAndTime() {
        prepareSubmission();
        when(corrections.save(any())).thenAnswer(call -> call.getArgument(0));
        var response = service.submit(userId, submission(IN, OUT));
        assertEquals("PENDING", response.status());
        assertEquals(userId, response.submittedBy());
        assertEquals(NOW, response.submittedAt());
        assertEquals("Missed check-out", response.reason());
        assertNull(response.decision());
        verifyNoInteractions(decisions);
    }

    @Test
    void deniesForeignAssignmentWithoutWritingAnything() {
        prepareSubmission();
        assignment.setEmployee(manager);
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> service.submit(userId, submission(IN, OUT)));
        verifyNoInteractions(corrections, decisions);
    }

    @Test
    void rejectsBadTimesOpenWindowsAndBlockingRequests() {
        prepareSubmission();
        assertError(ErrorCode.INVALID_REQUEST, () -> service.submit(userId, submission(IN, IN)));
        assertError(ErrorCode.INVALID_REQUEST, () -> service.submit(userId, submission(IN.minusSeconds(1), OUT)));
        assignment.setWindowEndUtc(NOW);
        assertError(ErrorCode.CORRECTION_CONFLICT, () -> service.submit(userId, submission(IN, OUT)));
        assignment.setWindowEndUtc(OUT);
        when(corrections.findBlocking(assignment.getId(), APPROVED)).thenReturn(List.of(correction()));
        assertError(ErrorCode.CORRECTION_CONFLICT, () -> service.submit(userId, submission(IN, OUT)));
        verify(corrections, never()).save(any());
    }

    @ParameterizedTest
    @EnumSource(AttendanceCorrectionDecision.Outcome.class)
    void decisionIsASeparateFinalAuditRecord(AttendanceCorrectionDecision.Outcome outcome) {
        prepareReview();
        when(decisions.save(any())).thenAnswer(call -> call.getArgument(0));
        var request = new CorrectionDto.Review(outcome, " Verified ");
        var response = service.review(managerUserId, correctionId, request);
        assertEquals(outcome.name(), response.status());
        assertEquals(new CorrectionDto.Decision(managerUserId, department.getId(), NOW, "Verified"), response.decision());
        var captured = ArgumentCaptor.forClass(AttendanceCorrectionDecision.class);
        verify(decisions).save(captured.capture());
        assertEquals(userId, captured.getValue().getCorrection().getSubmittedBy());
        when(decisions.existsById(correctionId)).thenReturn(true);
        assertError(ErrorCode.CORRECTION_CONFLICT, () -> service.review(managerUserId, correctionId, request));
        verify(decisions, times(1)).save(any());
        verify(corrections, never()).save(any());
    }

    @Test
    void rejectsReviewOutsideCurrentDepartmentAndSelfReview() {
        prepareReview();
        var request = new CorrectionDto.Review(APPROVED, "Verified");
        department.setManager(employee());
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> service.review(managerUserId, correctionId, request));
        when(accounts.requireEmployee(managerUserId, Role.Manager, true)).thenReturn(employee);
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> service.review(managerUserId, correctionId, request));
        verifyNoInteractions(decisions);
    }

    @Test
    void queuesAreScopedByLinkedEmployeeAndNeverUseCallerSuppliedDepartment() {
        when(accounts.requireEmployee(userId, Role.Employee, false)).thenReturn(employee);
        when(accounts.requireEmployee(managerUserId, Role.Manager, false)).thenReturn(manager);
        var page = AttendancePages.request(0, 20, "submittedAt", "id");
        when(corrections.findByAssignmentEmployeeId(employee.getId(), page)).thenReturn(Page.empty(page));
        when(corrections.findManaged(manager.getId(), managerUserId, page)).thenReturn(Page.empty(page));
        assertTrue(service.own(userId, 0, 20).getContent().isEmpty());
        assertTrue(service.managed(managerUserId, 0, 20).getContent().isEmpty());
        verify(corrections).findByAssignmentEmployeeId(employee.getId(), page);
        verify(corrections).findManaged(manager.getId(), managerUserId, page);
        verifyNoInteractions(decisions);
    }

    private void prepareSubmission() {
        when(accounts.requireEmployee(userId, Role.Employee, true)).thenReturn(employee);
        when(assignments.findForUpdateById(assignment.getId())).thenReturn(Optional.of(assignment));
    }

    private void prepareReview() {
        when(accounts.requireEmployee(managerUserId, Role.Manager, true)).thenReturn(manager);
        when(corrections.findForUpdateById(correctionId)).thenReturn(Optional.of(correction()));
        when(employees.findActiveByIdForReference(employee.getId())).thenReturn(Optional.of(employee));
        when(departments.findActiveByIdForReference(department.getId())).thenReturn(Optional.of(department));
    }

    private AttendanceCorrection correction() {
        return new AttendanceCorrection(assignment, userId, NOW.minusSeconds(1), IN, OUT, "Missed check-out");
    }

    private CorrectionDto.Submit submission(Instant in, Instant out) {
        return new CorrectionDto.Submit(assignment.getId(), in, out, " Missed check-out ");
    }

    private static Employee employee() {
        var result = new Employee();
        result.setId(UUID.randomUUID());
        return result;
    }

    private static void assertError(ErrorCode expected, Runnable action) {
        assertEquals(expected, assertThrows(AppException.class, action::run).getErrorCode());
    }
}