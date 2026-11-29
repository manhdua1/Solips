package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.AttendancePinDto;
import com.pandora.coreservice.entity.AttendanceCorrection;
import com.pandora.coreservice.entity.EmployeeStatus;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.AttendanceCorrectionDecisionRepository;
import com.pandora.coreservice.repo.AttendanceCorrectionRepository;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.ShiftAssignmentRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static com.pandora.coreservice.entity.AssignmentStatus.ASSIGNED;

@Service
public class AttendancePinService {
    private static final int DEVICE_LIMIT = 30;
    private static final int EMPLOYEE_LIMIT = 5;
    private static final long WINDOW_SECONDS = 15 * 60;

    private final KioskDeviceService devices;
    private final EmployeeRepository employees;
    private final ShiftAssignmentRepository assignments;
    private final AttendanceCorrectionRepository corrections;
    private final AttendanceCorrectionDecisionRepository decisions;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final boolean enabled;
    private final String dummyHash;

    public AttendancePinService(KioskDeviceService devices, EmployeeRepository employees, ShiftAssignmentRepository assignments,
                                AttendanceCorrectionRepository corrections, AttendanceCorrectionDecisionRepository decisions,
                                PasswordEncoder encoder, Clock attendanceClock,
                                @Value("${app.attendance.pin-enabled:false}") boolean enabled) {
        this.devices = devices;
        this.employees = employees;
        this.assignments = assignments;
        this.corrections = corrections;
        this.decisions = decisions;
        this.encoder = encoder;
        this.clock = attendanceClock;
        this.enabled = enabled;
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public void setup(UUID employeeId, AttendancePinDto.Setup request) {
        var employee = employees.findActiveByIdForUpdate(employeeId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        employee.setAttendancePinHash(encoder.encode(request.pin()));
    }

    // Expected rejection and validation errors must commit attempt counters; unexpected failures roll back.
    @Transactional(noRollbackFor = AppException.class)
    public AttendancePinDto.Receipt submit(String key, AttendancePinDto.Submit request) {
        var device = devices.requireActiveForUpdate(key);
        requireEnabled();
        var now = clock.instant();
        long seconds = now.getEpochSecond();
        if (expired(device.getAttendancePinWindow(), seconds)) {
            device.setAttendancePinWindow(seconds);
            device.setAttendancePinAttempts(0);
        }
        if (device.getAttendancePinAttempts() >= DEVICE_LIMIT) {
            throw new AppException(ErrorCode.PIN_ATTEMPT_LIMIT);
        }
        device.setAttendancePinAttempts(device.getAttendancePinAttempts() + 1);

        var employee = employees.findByCodeAndDeletedAtIsNull(request.employeeCode().strip()).orElse(null);
        String hash = employee != null && employee.getStatus() == EmployeeStatus.ACTIVE
                ? employee.getAttendancePinHash() : null;
        boolean eligible = hash != null;
        if (eligible) {
            if (expired(employee.getAttendancePinWindow(), seconds)) {
                employee.setAttendancePinWindow(seconds);
                employee.setAttendancePinAttempts(0);
            }
            eligible = employee.getAttendancePinAttempts() < EMPLOYEE_LIMIT;
            if (eligible) {
                employee.setAttendancePinAttempts(employee.getAttendancePinAttempts() + 1);
            }
        }
        if (!encoder.matches(request.pin(), eligible ? hash : dummyHash) || !eligible) {
            throw new AppException(ErrorCode.PIN_REJECTED);
        }

        var assignment = assignments.findForUpdateByEmployeeIdAndAssignmentDateAndPeriodAndStatus(
                        employee.getId(), request.workDate(), request.period(), ASSIGNED)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        AttendanceCorrectionService.validateProposal(corrections, assignment, now, request.checkIn(), request.checkOut());
        var correction = corrections.save(AttendanceCorrection.fromKiosk(assignment, device,
                now.truncatedTo(ChronoUnit.MICROS), request.checkIn(), request.checkOut()));
        return new AttendancePinDto.Receipt(correction.getId(), "PENDING");
    }

    @Transactional
    public AttendancePinDto.Receipt result(String key, UUID id) {
        var device = devices.requireActive(key);
        var correction = corrections.findByIdAndSubmittedDeviceId(id, device.getId())
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        var status = decisions.findById(correction.getId()).map(decision -> decision.getOutcome().name()).orElse("PENDING");
        return new AttendancePinDto.Receipt(id, status);
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new AppException(ErrorCode.PIN_DISABLED);
        }
    }

    private static boolean expired(Long startedAt, long now) {
        return startedAt == null || now - startedAt >= WINDOW_SECONDS;
    }
}