package com.pandora.coreservice.dto;

import com.pandora.coreservice.entity.ShiftType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public final class AttendancePinDto {
    private AttendancePinDto() {}

    public record Setup(@NotNull @Pattern(regexp = "[0-9]{6,12}") String pin) {
        @Override public String toString() { return "PIN setup [redacted]"; }
    }

    public record Submit(@NotBlank @Size(max = 255) String employeeCode,
                         @NotNull @Pattern(regexp = "[0-9]{6,12}") String pin,
                         @NotNull LocalDate workDate, @NotNull ShiftType period,
                         @NotNull Instant checkIn, @NotNull Instant checkOut) {
        @Override public String toString() { return "PIN submission [redacted]"; }
    }

    public record Receipt(UUID receiptId, String status) {}
}