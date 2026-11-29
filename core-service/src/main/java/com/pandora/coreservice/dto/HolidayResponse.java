package com.pandora.coreservice.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record HolidayResponse(UUID id, LocalDate holidayDate, String name, String description, Instant createdAt) {
}