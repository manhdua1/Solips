package com.pandora.coreservice.controller;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.security.AccountSession;
import com.pandora.coreservice.service.KioskDeviceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/devices")
@RequiredArgsConstructor
public class KioskDeviceController {
    private final KioskDeviceService devices;

    @PostMapping
    public ResponseEntity<ApiResponse<DeviceDto.Issued>> create(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody DeviceDto.Create request) {
        var actor = AccountSession.from(jwt).userId();
        var created = SecurityAudit.attempt(SecurityAudit.Action.DEVICE_CREATE, actor, null,
                () -> devices.create(actor, request));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(created));
    }

    @GetMapping
    public ApiResponse<PageResponse<DeviceDto.View>> list(@RequestParam(defaultValue = "0") int page,
                                                         @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(devices.list(page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<DeviceDto.View> get(@PathVariable UUID id) {
        return ApiResponse.success(devices.get(id));
    }

    @PutMapping("/{id}")
    public ApiResponse<DeviceDto.View> rename(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Valid @RequestBody DeviceDto.Rename request) {
        var actor = AccountSession.from(jwt).userId();
        return ApiResponse.success(SecurityAudit.attempt(SecurityAudit.Action.DEVICE_RENAME, actor, id,
                () -> devices.rename(actor, id, request)));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<DeviceDto.View> revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        var actor = AccountSession.from(jwt).userId();
        return ApiResponse.success(SecurityAudit.attempt(SecurityAudit.Action.DEVICE_REVOKE, actor, id,
                () -> devices.revoke(actor, id)));
    }

    @PostMapping("/{id}/revoke")
    public ApiResponse<DeviceDto.View> revokeAction(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return revoke(jwt, id);
    }
}