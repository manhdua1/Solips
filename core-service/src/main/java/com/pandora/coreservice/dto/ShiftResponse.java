package com.pandora.coreservice.dto;

import com.pandora.coreservice.entity.ShiftType;

import java.time.LocalTime;
import java.util.UUID;

public record ShiftResponse(UUID id, String name, ShiftType shiftType, LocalTime scheduledStartTime,
                            LocalTime scheduledEndTime, int graceMinutes, int windowBeforeMinutes,
                            int windowAfterMinutes) {
}