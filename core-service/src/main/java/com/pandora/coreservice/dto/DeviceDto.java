package com.pandora.coreservice.dto;

import com.pandora.coreservice.entity.KioskDevice.Status;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class DeviceDto {
    public static final String KEY_HEADER = "X-Kiosk-Key";

    private DeviceDto() {}

    public record Create(@NotBlank @Size(max = 100) String name, @Size(max = 50) String deviceCode) {}

    public record Rename(@NotBlank @Size(max = 100) String name) {}

    public record View(UUID id, String deviceCode, String name, Status status, Instant createdAt, Instant revokedAt) {}

    public record Issued(UUID id, String deviceCode, String name, Status status, Instant createdAt,
                         String rawKey, String secret) {
        @Override
        public String toString() {
            return "Issued[id=" + id + "]";
        }
    }

    public record KioskStatus(UUID deviceId, String deviceCode, String name, Status status, boolean writeEnabled) {}

    public record Receipt(boolean accepted, String reason, UUID requestId, Instant recordedAt) {}
}