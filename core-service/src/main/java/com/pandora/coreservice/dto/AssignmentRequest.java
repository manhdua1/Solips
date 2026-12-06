package com.pandora.coreservice.dto;

import com.pandora.coreservice.entity.ShiftType;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.LocalDate;
import java.util.UUID;

public record AssignmentRequest(UUID employeeId, @NotNull UUID shiftId, @NotNull LocalDate assignmentDate,
                                @JsonDeserialize(using = AttendanceInput.Period.class) ShiftType period) {
}