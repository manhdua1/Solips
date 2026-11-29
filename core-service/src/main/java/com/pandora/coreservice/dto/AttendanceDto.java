package com.pandora.coreservice.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public final class AttendanceDto {
    private AttendanceDto() {}

    public record Daily(UUID id, UUID employeeId, String employeeCode, String employeeFullName, LocalDate workDate,
                        long workedMinutes, long lateMinutes, long earlyLeaveMinutes, int absentCount,
                        boolean missingOut, boolean holiday, Instant aggregatedAt) {}

    public record Log(UUID id, UUID employeeId, String employeeCode, String employeeFullName, UUID assignmentId,
                      UUID deviceId, String deviceCode, Instant scanTime, double livenessScore, double matchScore,
                      String frameSha256, Instant createdAt) {}
}