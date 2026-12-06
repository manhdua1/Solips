package com.pandora.coreservice.dto;

import com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public final class CorrectionDto {
    private CorrectionDto() {}

    public record Submit(@NotNull UUID assignmentId, @NotNull Instant checkIn, @NotNull Instant checkOut,
                         @NotBlank @Size(max = 500) String reason) {}

    public record Review(@NotNull Outcome outcome, @NotBlank @Size(max = 500) String reason) {}

    public record EligibleAssignment(UUID id, LocalDate workDate, String shiftName,
                                     Instant windowStart, Instant windowEnd) {}

    public record Correction(UUID id, UUID assignmentId, UUID employeeId, LocalDate workDate, Instant checkIn,
                             Instant checkOut, String reason, UUID submittedBy, UUID submittedDeviceId, Instant submittedAt,
                             String status, Decision decision) {}

    public record Decision(UUID reviewedBy, UUID departmentId, Instant reviewedAt, String reason) {}
}