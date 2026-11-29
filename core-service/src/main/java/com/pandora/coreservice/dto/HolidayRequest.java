package com.pandora.coreservice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record HolidayRequest(@NotNull LocalDate holidayDate, @NotBlank @Size(max = 100) String name,
                             @Size(max = 255) String description) {
}