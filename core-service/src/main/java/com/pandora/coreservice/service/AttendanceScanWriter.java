package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.entity.AssignmentStatus;
import com.pandora.coreservice.entity.AttendanceLog;
import com.pandora.coreservice.entity.EmployeeStatus;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.AttendanceLogRepository;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.ShiftAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AttendanceScanWriter {
    private final KioskDeviceService devices;
    private final AttendanceLogRepository logs;
    private final KioskRecognitionService recognition;
    private final EmployeeRepository employees;
    private final ShiftAssignmentRepository assignments;
    private final AttendanceDedup dedup;
    private final Clock attendanceClock;

    @Transactional(readOnly = true)
    public ReplayCheck replay(String key, UUID requestId) {
        var device = devices.requireActive(key);
        var receipt = logs.findReceipt(requestId).map(row -> KioskAttendanceService.ownedReceipt(
                device, requestId, row, ErrorCode.INVALID_REQUEST));
        return new ReplayCheck(device.getId(), receipt);
    }

    public record ReplayCheck(UUID deviceId, Optional<DeviceDto.Receipt> receipt) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DeviceDto.Receipt write(String key, UUID requestId, Instant scanTime,
                                   FaceServiceClient.AttendanceInference inference) {
        var device = devices.requireActiveForUpdate(key);
        var receipt = logs.findReceipt(requestId);
        if (receipt.isPresent()) {
            return KioskAttendanceService.ownedReceipt(device, requestId, receipt.get(), ErrorCode.INVALID_REQUEST);
        }
        var match = recognition.match(inference.embedding());
        if (match.employeeId() == null) {
            throw new AppException(ErrorCode.ATTENDANCE_NO_MATCH);
        }
        UUID employeeId = match.employeeId();
        // The employee lock serializes the DB guard across devices and assignment boundaries.
        var employee = employees.findActiveByIdForUpdate(employeeId)
                .filter(row -> row.getStatus() == EmployeeStatus.ACTIVE)
                .orElseThrow(() -> new AppException(ErrorCode.ATTENDANCE_NO_MATCH));
        // Enrollment updates take the same employee lock. Recheck the match after acquiring it.
        var confirmed = recognition.match(inference.embedding());
        if (!employeeId.equals(confirmed.employeeId())) {
            throw new AppException(ErrorCode.ATTENDANCE_NO_MATCH);
        }
        var windows = assignments.findOpenForUpdate(employee.getId(), AssignmentStatus.ASSIGNED, scanTime);
        if (windows.size() != 1) {
            throw new AppException(ErrorCode.ATTENDANCE_NO_WINDOW);
        }
        var window = AttendanceDedup.WINDOW;
        if (logs.existsByAssignmentEmployeeIdAndScanTimeGreaterThanAndScanTimeLessThan(
                employeeId, scanTime.minus(window), scanTime.plus(window))) {
            throw new AppException(ErrorCode.ATTENDANCE_DUPLICATE);
        }
        // Do not release an uncertain reservation: expiry bounds a retry after rollback.
        dedup.reserve(employeeId, requestId);

        var log = new AttendanceLog();
        log.setRequestId(requestId);
        log.setDevice(device);
        log.setAssignment(windows.getFirst());
        log.setScanTime(scanTime);
        log.setCreatedAt(attendanceClock.instant().truncatedTo(ChronoUnit.MICROS));
        log.setLivenessScore(inference.livenessScore());
        log.setMatchScore(confirmed.score());
        log.setFrameSha256(inference.frameSha256());
        log.setPolicyFingerprint(inference.policyFingerprint());
        logs.saveAndFlush(log);
        return new DeviceDto.Receipt(true, "SUCCESS", requestId, scanTime);
    }
}