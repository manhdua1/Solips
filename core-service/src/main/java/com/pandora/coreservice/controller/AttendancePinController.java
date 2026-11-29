package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.AttendancePinDto;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.service.AttendancePinService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class AttendancePinController {
    private final AttendancePinService pins;

    @PutMapping("/api/admin/attendance/pins/{employeeId}")
    public ResponseEntity<Void> setup(@PathVariable UUID employeeId, @Valid @RequestBody AttendancePinDto.Setup request) {
        pins.setup(employeeId, request);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/api/kiosk/attendance/pin")
    public ResponseEntity<ApiResponse<AttendancePinDto.Receipt>> submit(
            @RequestHeader(value = DeviceDto.KEY_HEADER, required = false) String key,
            @Valid @RequestBody AttendancePinDto.Submit request) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(ApiResponse.success(pins.submit(key, request)));
    }

    @GetMapping("/api/kiosk/attendance/pin/result/{id}")
    public ResponseEntity<ApiResponse<AttendancePinDto.Receipt>> result(
            @RequestHeader(value = DeviceDto.KEY_HEADER, required = false) String key, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(pins.result(key, id)));
    }
}