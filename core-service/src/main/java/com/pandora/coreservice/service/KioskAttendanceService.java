package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.entity.KioskDevice;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.AttendanceLogRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class KioskAttendanceService {
    private final KioskDeviceService devices;
    private final AttendanceLogRepository logs;
    private final AttendanceScanWriter writer;
    private final FaceServiceClient face;
    private final Clock attendanceClock;
    private final boolean writeConfigured;
    private final String expectedPolicy;

    public KioskAttendanceService(KioskDeviceService devices, AttendanceLogRepository logs,
                                  AttendanceScanWriter writer, FaceServiceClient face, Clock attendanceClock,
                                  @Value("${app.attendance.write-enabled:false}") boolean enabled,
                                  @Value("${app.attendance.expected-policy-fingerprint:}") String expectedPolicy) {
        this.devices = devices;
        this.logs = logs;
        this.writer = writer;
        this.face = face;
        this.attendanceClock = attendanceClock;
        this.expectedPolicy = expectedPolicy.strip();
        this.writeConfigured = enabled && this.expectedPolicy.matches("[0-9a-f]{64}");
    }

    @Transactional(readOnly = true)
    public DeviceDto.KioskStatus status(String key) {
        KioskDevice device = devices.requireActive(key);
        return new DeviceDto.KioskStatus(device.getId(), device.getDeviceCode(), device.getName(),
                device.getStatus(), writeConfigured);
    }

    public DeviceDto.Receipt submit(String key, UUID requestId, MultipartFile image) {
        var scanTime = attendanceClock.instant().truncatedTo(ChronoUnit.MICROS);
        var receipt = writer.replay(key, requestId);
        if (receipt.isPresent()) {
            return receipt.get();
        }
        if (!writeConfigured) {
            throw new AppException(ErrorCode.ATTENDANCE_WRITE_DISABLED);
        }
        var inference = face.inferAttendance(image, expectedPolicy);
        try {
            return writer.write(key, requestId, scanTime, inference);
        } catch (DataIntegrityViolationException e) {
            // The globally unique request ID may have been won by another device/employee.
            return writer.replay(key, requestId).orElseThrow(() -> e);
        }
    }

    @Transactional(readOnly = true)
    public DeviceDto.Receipt result(String key, UUID requestId) {
        KioskDevice device = devices.requireActive(key);
        var receipt = logs.findReceipt(requestId).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        return ownedReceipt(device, requestId, receipt, ErrorCode.RESOURCE_NOT_FOUND);
    }

    static DeviceDto.Receipt ownedReceipt(KioskDevice device, UUID requestId,
                                                   AttendanceLogRepository.ReceiptSource receipt, ErrorCode notOwned) {
        if (!device.getId().equals(receipt.getDeviceId())) {
            throw new AppException(notOwned);
        }
        return new DeviceDto.Receipt(true, "SUCCESS", requestId, receipt.getScanTime());
    }
}