package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.AttendancePinDto;
import com.pandora.coreservice.entity.*;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;

import java.time.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.pandora.coreservice.entity.AssignmentStatus.ASSIGNED;
import static com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome.APPROVED;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AttendancePinServiceTest {
    private final KioskDeviceService devices = mock(KioskDeviceService.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final ShiftAssignmentRepository assignments = mock(ShiftAssignmentRepository.class);
    private final AttendanceCorrectionRepository corrections = mock(AttendanceCorrectionRepository.class);
    private final AttendanceCorrectionDecisionRepository decisions = mock(AttendanceCorrectionDecisionRepository.class);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final Instant now = Instant.parse("2026-11-29T10:00:00Z");
    private final Clock clock = mock(Clock.class);
    private final Employee employee = new Employee();
    private final KioskDevice device = new KioskDevice();
    private final UUID receiptId = UUID.randomUUID();
    private final AttendancePinDto.Submit request = new AttendancePinDto.Submit("E01", "823591",
            LocalDate.parse("2026-11-28"), ShiftType.MORNING, now.minusSeconds(7200), now.minusSeconds(3600));
    private AttendancePinService service;

    @BeforeEach
    void setup() {
        when(clock.instant()).thenReturn(now);
        employee.setId(UUID.randomUUID());
        device.setId(UUID.randomUUID());
        employee.setAttendancePinHash(encoder.encode(request.pin()));
        when(devices.requireActiveForUpdate("device-key")).thenReturn(device);
        when(devices.requireActive("device-key")).thenReturn(device);
        when(employees.findByCodeAndDeletedAtIsNull("E01")).thenReturn(Optional.of(employee));
        service = service(true);
    }

    @Test
    void featureOffDoesNotConsumeAttemptsOrLookUpEmployee() {
        assertRejected(ErrorCode.PIN_DISABLED, () -> service(false).submit("device-key", request));
        verify(devices).requireActiveForUpdate("device-key");
        assertEquals(0, device.getAttendancePinAttempts());
        verifyNoInteractions(employees, assignments, corrections);
    }

    @Test
    void capsEmployeeAcrossDevicesAndResetsAfterWindow() {
        var invalid = new AttendancePinDto.Submit("E01", "000000", request.workDate(), request.period(), request.checkIn(), request.checkOut());
        for (int i = 0; i < 5; i++) {
            assertRejected(ErrorCode.PIN_REJECTED, () -> service.submit("device-key", invalid));
        }
        when(devices.requireActiveForUpdate("another-key")).thenReturn(new KioskDevice());
        assertRejected(ErrorCode.PIN_REJECTED, () -> service.submit("another-key", request));
        assertEquals(5, employee.getAttendancePinAttempts());
        verifyNoInteractions(assignments, corrections);
        when(clock.instant()).thenReturn(now.plusSeconds(900));
        assertRejected(ErrorCode.RESOURCE_NOT_FOUND, () -> service.submit("device-key", request));
        assertEquals(1, employee.getAttendancePinAttempts());
        assertEquals(1, device.getAttendancePinAttempts());
    }

    @Test
    void unknownCodesConsumeBoundedDeviceBudgetAndRejectionsAreNonRollback() throws Exception {
        when(employees.findByCodeAndDeletedAtIsNull("E01")).thenReturn(Optional.empty());
        for (int i = 0; i < 30; i++) {
            assertRejected(ErrorCode.PIN_REJECTED, () -> service.submit("device-key", request));
        }
        assertRejected(ErrorCode.PIN_ATTEMPT_LIMIT, () -> service.submit("device-key", request));
        assertEquals(30, device.getAttendancePinAttempts());
        verify(employees, times(30)).findByCodeAndDeletedAtIsNull("E01");
        var method = AttendancePinService.class.getMethod("submit", String.class, AttendancePinDto.Submit.class);
        var transaction = new AnnotationTransactionAttributeSource().getTransactionAttribute(method, AttendancePinService.class);
        assertFalse(transaction.rollbackOn(new AppException(ErrorCode.PIN_REJECTED)));
        assertTrue(transaction.rollbackOn(new IllegalStateException()));
    }

    @Test
    void setupStoresOnlyBcryptHashAndDoesNotResetLimiter() {
        when(employees.findActiveByIdForUpdate(employee.getId())).thenReturn(Optional.of(employee));
        employee.setAttendancePinAttempts(5);
        service.setup(employee.getId(), new AttendancePinDto.Setup("006128"));
        assertNotEquals("006128", employee.getAttendancePinHash());
        assertTrue(encoder.matches("006128", employee.getAttendancePinHash()));
        assertEquals(5, employee.getAttendancePinAttempts());
    }

    @Test
    void submitsPendingCorrectionAndOnlyOriginDeviceReadsReceipt() {
        var assignment = mock(ShiftAssignment.class);
        var assignmentId = UUID.randomUUID();
        when(assignment.getId()).thenReturn(assignmentId);
        when(assignment.getStatus()).thenReturn(ASSIGNED);
        when(assignment.getWindowStartUtc()).thenReturn(request.checkIn());
        when(assignment.getWindowEndUtc()).thenReturn(request.checkOut());
        when(assignments.findForUpdateByEmployeeIdAndAssignmentDateAndPeriodAndStatus(employee.getId(),
                request.workDate(), request.period(), ASSIGNED)).thenReturn(Optional.of(assignment));
        when(corrections.save(any())).thenAnswer(invocation -> {
            AttendanceCorrection correction = invocation.getArgument(0);
            assertNull(correction.getSubmittedBy());
            assertSame(device, correction.getSubmittedDevice());
            assertEquals(request.checkIn(), correction.getCheckIn());
            assertEquals(request.checkOut(), correction.getCheckOut());
            ReflectionTestUtils.setField(correction, "id", receiptId);
            when(corrections.findByIdAndSubmittedDeviceId(receiptId, device.getId())).thenReturn(Optional.of(correction));
            return correction;
        });
        assertEquals(new AttendancePinDto.Receipt(receiptId, "PENDING"), service.submit("device-key", request));
        verifyNoInteractions(decisions);
        assertEquals("PENDING", service.result("device-key", receiptId).status());
        var other = new KioskDevice();
        other.setId(UUID.randomUUID());
        when(devices.requireActive("other-key")).thenReturn(other);
        assertRejected(ErrorCode.RESOURCE_NOT_FOUND, () -> service.result("other-key", receiptId));
        when(corrections.findBlocking(assignmentId, APPROVED)).thenReturn(List.of(mock(AttendanceCorrection.class)));
        assertRejected(ErrorCode.CORRECTION_CONFLICT, () -> service.submit("device-key", request));
        verify(corrections, times(1)).save(any());
    }

    private AttendancePinService service(boolean enabled) {
        return new AttendancePinService(devices, employees, assignments, corrections, decisions, encoder, clock, enabled);
    }

    private static void assertRejected(ErrorCode expected, Runnable action) {
        assertEquals(expected, assertThrows(AppException.class, action::run).getErrorCode());
    }
}