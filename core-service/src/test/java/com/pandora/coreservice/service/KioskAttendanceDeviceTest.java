package com.pandora.coreservice.service;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.security.SecurityRequestLimits;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.entity.KioskDevice;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.AttendanceLogRepository;
import com.pandora.coreservice.repo.KioskDeviceRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class KioskAttendanceDeviceTest {
    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00Z");
    private final KioskDeviceRepository repository = mock(KioskDeviceRepository.class);
    private final AttendanceLogRepository logs = mock(AttendanceLogRepository.class);
    private final UUID administrator = UUID.randomUUID();
    private final SecurityAudit audit = mock(SecurityAudit.class);
    private final SecurityRequestLimits limits = mock(SecurityRequestLimits.class);
    private final KioskDeviceService devices = new KioskDeviceService(repository, Clock.fixed(NOW, ZoneOffset.UTC), audit);
    private final AttendanceScanWriter writer = new AttendanceScanWriter(devices, logs, null, null, null, null, null);
    private final FaceServiceClient face = mock(FaceServiceClient.class);
    private final KioskAttendanceService attendance = new KioskAttendanceService(devices, logs, writer, face,
            Clock.fixed(NOW, ZoneOffset.UTC), limits, false, "");

    @Test
    void issuedKeyAuthenticatesOnlyUntilRevocationAndIsNeverStored() {
        var row = new KioskDevice[1];
        when(repository.saveAndFlush(any(KioskDevice.class))).thenAnswer(invocation -> {
            row[0] = invocation.getArgument(0);
            row[0].setId(UUID.randomUUID());
            return row[0];
        });
        var issued = devices.create(administrator, new DeviceDto.Create(" Main entrance ", null));
        assertTrue(issued.deviceCode().startsWith("DEV-"));
        assertEquals("Main entrance", issued.name());
        assertEquals("kiosk_" + issued.secret(), issued.rawKey());
        assertFalse(issued.toString().contains(issued.secret()));
        assertTrue(row[0].getKeyHash().matches("[0-9a-f]{64}"));
        assertNotEquals(issued.rawKey(), row[0].getKeyHash());
        when(repository.findByKeyHash(row[0].getKeyHash())).thenReturn(Optional.of(row[0]));
        when(repository.findForUpdateById(issued.id())).thenReturn(Optional.of(row[0]));
        assertEquals(issued.id(), attendance.status(issued.rawKey()).deviceId());
        assertFalse(attendance.status(issued.rawKey()).writeEnabled());
        assertEquals(ErrorCode.UNAUTHENTICATED, assertThrows(AppException.class,
                () -> attendance.status(issued.secret())).getErrorCode());
        assertEquals(NOW, devices.revoke(administrator, issued.id()).revokedAt());
        assertEquals(NOW, devices.revoke(administrator, issued.id()).revokedAt());
        UUID request = UUID.randomUUID();
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(AppException.class,
                () -> attendance.result(issued.rawKey(), request)).getErrorCode());
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(AppException.class,
                () -> attendance.submit(issued.rawKey(), request, null)).getErrorCode());
        verify(audit).committedMutation(SecurityAudit.Action.DEVICE_CREATE, administrator, issued.id(), SecurityAudit.Outcome.SUCCESS);
        verify(audit).committedMutation(SecurityAudit.Action.DEVICE_REVOKE, administrator, issued.id(), SecurityAudit.Outcome.SUCCESS);
        verify(audit).committedMutation(SecurityAudit.Action.DEVICE_REVOKE, administrator, issued.id(), SecurityAudit.Outcome.NO_CHANGE);
        verifyNoInteractions(logs, limits);
    }

    @Test
    void replaysOnlyAnExistingOwnedLogAndDoesNotWrite() {
        KioskDevice device = new KioskDevice();
        device.setId(UUID.randomUUID());
        String key = "kiosk_" + "A".repeat(43);
        when(repository.findByKeyHash(any())).thenReturn(Optional.of(device));
        UUID request = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        when(logs.findReceipt(request)).thenReturn(Optional.of(receipt(device.getId())));
        when(logs.findReceipt(foreign)).thenReturn(Optional.of(receipt(UUID.randomUUID())));
        assertEquals(new DeviceDto.Receipt(true, "SUCCESS", request, NOW), attendance.submit(key, request, null));
        assertEquals(attendance.submit(key, request, null), attendance.result(key, request));
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(AppException.class,
                () -> attendance.submit(key, foreign, null)).getErrorCode());
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, assertThrows(AppException.class,
                () -> attendance.result(key, foreign)).getErrorCode());
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, assertThrows(AppException.class,
                () -> attendance.result(key, missing)).getErrorCode());
        assertEquals(ErrorCode.ATTENDANCE_WRITE_DISABLED, assertThrows(AppException.class,
                () -> attendance.submit(key, missing, null)).getErrorCode());
        verify(logs, times(3)).findReceipt(request);
        verify(logs, times(2)).findReceipt(foreign);
        verify(logs, times(2)).findReceipt(missing);
        verifyNoMoreInteractions(logs);
        verifyNoInteractions(face, limits);
    }

    private static AttendanceLogRepository.ReceiptSource receipt(UUID deviceId) {
        return new AttendanceLogRepository.ReceiptSource() {
            public UUID getDeviceId() { return deviceId; }
            public Instant getScanTime() { return NOW; }
        };
    }
}