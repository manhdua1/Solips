package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.service.KioskDeviceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/devices")
@RequiredArgsConstructor
public class KioskDeviceController {
    private final KioskDeviceService devices;

    @PostMapping
    public ResponseEntity<ApiResponse<DeviceDto.Issued>> create(@Valid @RequestBody DeviceDto.Create request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(devices.create(request)));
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
    public ApiResponse<DeviceDto.View> rename(@PathVariable UUID id, @Valid @RequestBody DeviceDto.Rename request) {
        return ApiResponse.success(devices.rename(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<DeviceDto.View> revoke(@PathVariable UUID id) {
        return ApiResponse.success(devices.revoke(id));
    }

    @PostMapping("/{id}/revoke")
    public ApiResponse<DeviceDto.View> revokeAction(@PathVariable UUID id) {
        return revoke(id);
    }
}