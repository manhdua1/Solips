package com.pandora.coreservice.service;

import com.pandora.coreservice.security.SecurityRequestLimits;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.dto.FaceEmbeddingResult;
import com.pandora.coreservice.entity.*;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.AttendanceLogRepository;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.ShiftAssignmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockMultipartFile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AttendanceScanWriterTest {
    private static final String KEY = "test-key";
    private static final String HASH = "a".repeat(64);
    private static final String POLICY = "b".repeat(64);
    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00.123456Z");
    private static final Clock CLOCK = Clock.fixed(NOW.plusNanos(789), ZoneOffset.UTC);
    private final UUID request = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();
    private final KioskDevice device = new KioskDevice();
    private final Employee employee = new Employee();
    private final ShiftAssignment assignment = new ShiftAssignment();
    private final FaceEmbeddingResult embedding = FaceEmbeddingResult.builder().build();
    private final FaceServiceClient.AttendanceInference inference =
            new FaceServiceClient.AttendanceInference(embedding, .92, HASH, POLICY);
    private final KioskDeviceService devices = mock(KioskDeviceService.class);
    private final AttendanceLogRepository logs = mock(AttendanceLogRepository.class);
    private final KioskRecognitionService recognition = mock(KioskRecognitionService.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final ShiftAssignmentRepository assignments = mock(ShiftAssignmentRepository.class);
    private final SecurityRequestLimits limits = mock(SecurityRequestLimits.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final AttendanceScanWriter writer = new AttendanceScanWriter(devices, logs, recognition, employees,
            assignments, new AttendanceDedup(redis), CLOCK);

    @BeforeEach
    void setup() {
        device.setId(UUID.randomUUID());
        employee.setId(employeeId);
        employee.setStatus(EmployeeStatus.ACTIVE);
        when(devices.requireActive(KEY)).thenReturn(device);
        when(devices.requireActiveForUpdate(KEY)).thenReturn(device);
        when(recognition.match(embedding)).thenReturn(new KioskRecognitionService.Match(employeeId, .8, "MATCHED"));
        when(employees.findActiveByIdForUpdate(employeeId)).thenReturn(Optional.of(employee));
        when(assignments.findOpenForUpdate(employeeId, AssignmentStatus.ASSIGNED, NOW)).thenReturn(List.of(assignment));
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    void authenticatedSubmissionUsesServerTimeAndReservesBeforePersistingAuditMetadata() {
        var image = new MockMultipartFile("image", new byte[]{1});
        var face = mock(FaceServiceClient.class);
        when(face.inferAttendance(image, POLICY)).thenReturn(inference);
        when(values.setIfAbsent(redisKey(), request.toString(), Duration.ofSeconds(60))).thenReturn(true);
        var service = new KioskAttendanceService(devices, logs, writer, face, CLOCK, limits, true, POLICY);

        assertEquals(new DeviceDto.Receipt(true, "SUCCESS", request, NOW), service.submit(KEY, request, image));
        var row = ArgumentCaptor.forClass(AttendanceLog.class);
        var order = inOrder(devices, limits, face, employees, assignments, logs, values);
        order.verify(devices).requireActive(KEY);
        order.verify(limits).faceDevice(device.getId());
        order.verify(face).inferAttendance(image, POLICY);
        order.verify(devices).requireActiveForUpdate(KEY);
        order.verify(employees).findActiveByIdForUpdate(employeeId);
        order.verify(assignments).findOpenForUpdate(employeeId, AssignmentStatus.ASSIGNED, NOW);
        order.verify(logs).existsByAssignmentEmployeeIdAndScanTimeGreaterThanAndScanTimeLessThan(
                employeeId, NOW.minusSeconds(60), NOW.plusSeconds(60));
        order.verify(values).setIfAbsent(redisKey(), request.toString(), Duration.ofSeconds(60));
        order.verify(logs).saveAndFlush(row.capture());
        assertAll(() -> assertSame(device, row.getValue().getDevice()),
                () -> assertSame(assignment, row.getValue().getAssignment()),
                () -> assertEquals(NOW, row.getValue().getScanTime()),
                () -> assertEquals(HASH, row.getValue().getFrameSha256()),
                () -> assertEquals(POLICY, row.getValue().getPolicyFingerprint()),
                () -> assertEquals(.92, row.getValue().getLivenessScore()),
                () -> assertEquals(.8, row.getValue().getMatchScore()));
    }

    @Test
    void redisDenialMissingReplyAndOutageAllPreventDatabaseInserts() {
        when(values.setIfAbsent(redisKey(), request.toString(), Duration.ofSeconds(60)))
                .thenReturn(false, null).thenThrow(new RedisConnectionFailureException("test"));
        rejects(ErrorCode.ATTENDANCE_DUPLICATE);
        rejects(ErrorCode.ATTENDANCE_DEDUP_UNAVAILABLE);
        rejects(ErrorCode.ATTENDANCE_DEDUP_UNAVAILABLE);
    }

    @Test
    void dbDuplicateBlocksScanEvenIfRedisKeyWasLost() {
        when(logs.existsByAssignmentEmployeeIdAndScanTimeGreaterThanAndScanTimeLessThan(
                employeeId, NOW.minusSeconds(60), NOW.plusSeconds(60))).thenReturn(true);
        rejects(ErrorCode.ATTENDANCE_DUPLICATE);
        verifyNoInteractions(redis);
    }

    @Test
    void rejectsInactiveEmployeeAndMissingOrAmbiguousWindows() {
        employee.setStatus(EmployeeStatus.INACTIVE);
        rejects(ErrorCode.ATTENDANCE_NO_MATCH);
        employee.setStatus(EmployeeStatus.ACTIVE);
        when(assignments.findOpenForUpdate(employeeId, AssignmentStatus.ASSIGNED, NOW))
                .thenReturn(List.of(), List.of(assignment, new ShiftAssignment()));
        rejects(ErrorCode.ATTENDANCE_NO_WINDOW);
        rejects(ErrorCode.ATTENDANCE_NO_WINDOW);
        verifyNoInteractions(redis);
    }

    @Test
    void revocationAndCommittedIdempotencyAreCheckedBeforeMatching() {
        var existing = mock(AttendanceLogRepository.ReceiptSource.class);
        when(existing.getDeviceId()).thenReturn(device.getId());
        when(existing.getScanTime()).thenReturn(NOW.minusSeconds(1));
        when(logs.findReceipt(request)).thenReturn(Optional.of(existing));
        assertEquals(NOW.minusSeconds(1), writer.write(KEY, request, NOW, inference).recordedAt());
        when(devices.requireActiveForUpdate(KEY)).thenThrow(new AppException(ErrorCode.ACCESS_DENIED));
        rejects(ErrorCode.ACCESS_DENIED);
        verifyNoInteractions(recognition, redis);
    }

    @Test
    void theFlagAloneCannotEnableWrites() {
        var face = mock(FaceServiceClient.class);
        var service = new KioskAttendanceService(devices, logs, writer, face, CLOCK, limits, true, "invalid");
        assertFalse(service.status(KEY).writeEnabled());
        assertEquals(ErrorCode.ATTENDANCE_WRITE_DISABLED,
                assertThrows(AppException.class, () -> service.submit(KEY, request, null)).getErrorCode());
        verifyNoInteractions(face, redis);
    }

    @Test
    void unavailableFaceQuotaPreventsInferenceAndWriterSideEffects() {
        var face = mock(FaceServiceClient.class);
        var service = new KioskAttendanceService(devices, logs, writer, face, CLOCK, limits, true, POLICY);
        doThrow(new AppException(ErrorCode.SECURITY_ENFORCEMENT_UNAVAILABLE)).when(limits).faceDevice(device.getId());
        assertEquals(ErrorCode.SECURITY_ENFORCEMENT_UNAVAILABLE,
                assertThrows(AppException.class, () -> service.submit(KEY, request, null)).getErrorCode());
        verifyNoInteractions(face);
        verify(devices, never()).requireActiveForUpdate(any());
    }

    private String redisKey() {
        return "solips:attendance:scan:" + employeeId;
    }

    private void rejects(ErrorCode error) {
        assertEquals(error, assertThrows(AppException.class, () -> writer.write(KEY, request, NOW, inference)).getErrorCode());
        verify(logs, never()).saveAndFlush(any());
    }
}