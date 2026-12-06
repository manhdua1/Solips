package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.service.KioskAttendanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/kiosk/attendance")
@RequiredArgsConstructor
public class KioskAttendanceController {
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final long MAX_BYTES = 2L * 1024 * 1024;
    private final KioskAttendanceService attendance;

    @GetMapping("/status")
    public ApiResponse<DeviceDto.KioskStatus> status(@RequestHeader(value = DeviceDto.KEY_HEADER, required = false) String key) {
        return ApiResponse.success(attendance.status(key));
    }

    @PostMapping(path = {"", "/scan"}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<DeviceDto.Receipt> scan(@RequestHeader(value = DeviceDto.KEY_HEADER, required = false) String key,
                                                @RequestParam String requestId,
                                                @RequestParam(required = false) Instant clientCaptureTime,
                                                @RequestPart MultipartFile image) {
        if (image.isEmpty()) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        if (image.getSize() > MAX_BYTES) {
            throw new AppException(ErrorCode.UPLOAD_TOO_LARGE);
        }
        if (image.getContentType() == null || !IMAGE_TYPES.contains(image.getContentType())) {
            throw new AppException(ErrorCode.UNSUPPORTED_MEDIA_TYPE);
        }
        return ApiResponse.success(attendance.submit(key, parseRequestId(requestId), image));
    }

    @GetMapping("/result/{requestId}")
    public ApiResponse<DeviceDto.Receipt> result(@RequestHeader(value = DeviceDto.KEY_HEADER, required = false) String key,
                                                  @PathVariable String requestId) {
        return ApiResponse.success(attendance.result(key, parseRequestId(requestId)));
    }

    private static UUID parseRequestId(String input) {
        UUID value = UUID.fromString(input);
        if (!value.toString().equalsIgnoreCase(input)) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        return value;
    }
}