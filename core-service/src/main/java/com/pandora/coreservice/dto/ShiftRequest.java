package com.pandora.coreservice.dto;

import com.pandora.coreservice.entity.ShiftType;
import jakarta.validation.constraints.*;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.LocalTime;

public record ShiftRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull @JsonDeserialize(using = AttendanceInput.Period.class) ShiftType shiftType,
        @NotNull LocalTime scheduledStartTime,
        @NotNull LocalTime scheduledEndTime,
        @Min(0) @Max(1440) @JsonDeserialize(using = AttendanceInput.Minutes.class) Integer graceMinutes,
        @Min(0) @Max(1440) @JsonDeserialize(using = AttendanceInput.Minutes.class) Integer windowBeforeMinutes,
        @Min(0) @Max(1440) @JsonDeserialize(using = AttendanceInput.Minutes.class) Integer windowAfterMinutes) {
}