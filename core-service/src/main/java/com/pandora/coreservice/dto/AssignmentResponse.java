package com.pandora.coreservice.dto;

import com.pandora.coreservice.entity.AssignmentStatus;
import com.pandora.coreservice.entity.ShiftType;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

public record AssignmentResponse(UUID id, UUID employeeId, String employeeCode, String employeeName,
                                 UUID shiftId, String shiftName, LocalDate assignmentDate, ShiftType period,
                                 AssignmentStatus status, LocalTime snapshotStartTime, LocalTime snapshotEndTime,
                                 int snapshotGraceSeconds, Instant windowStartUtc, Instant windowEndUtc,
                                 boolean frozen) {
}