package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.CorrectionDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.service.AttendanceCorrectionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.UUID;

import static com.pandora.coreservice.service.AttendanceAccountService.subject;

@RestController
@RequestMapping("/api/manager/attendance/corrections")
@RequiredArgsConstructor
public class ManagerAttendanceController {
    private final AttendanceCorrectionService corrections;

    @GetMapping
    public ApiResponse<PageResponse<CorrectionDto.Correction>> list(Principal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(corrections.managed(subject(principal.getName()), page, size));
    }

    @PostMapping("/{id}/decision")
    public ApiResponse<CorrectionDto.Correction> review(Principal principal, @PathVariable UUID id,
            @Valid @RequestBody CorrectionDto.Review request) {
        return ApiResponse.success(corrections.review(subject(principal.getName()), id, request));
    }
}