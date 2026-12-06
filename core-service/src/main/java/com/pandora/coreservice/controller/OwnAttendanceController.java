package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.AttendanceDto;
import com.pandora.coreservice.dto.CorrectionDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.service.AttendanceCorrectionService;
import com.pandora.coreservice.service.AttendanceHistoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;

import static com.pandora.coreservice.service.AttendanceAccountService.subject;
import static org.springframework.format.annotation.DateTimeFormat.ISO.DATE;

@RestController
@RequestMapping("/api/attendance/me")
@RequiredArgsConstructor
public class OwnAttendanceController {
    private final AttendanceHistoryService history;
    private final AttendanceCorrectionService corrections;

    @GetMapping("/daily")
    public ApiResponse<PageResponse<AttendanceDto.Daily>> daily(Principal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate date,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate toDate) {
        return ApiResponse.success(history.ownDaily(subject(principal.getName()), page, size, date, fromDate, toDate));
    }

    @GetMapping("/assignments")
    public ApiResponse<PageResponse<CorrectionDto.EligibleAssignment>> assignments(Principal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(corrections.closedAssignments(subject(principal.getName()), page, size));
    }

    @GetMapping("/corrections")
    public ApiResponse<PageResponse<CorrectionDto.Correction>> corrections(Principal principal,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(corrections.own(subject(principal.getName()), page, size));
    }

    @PostMapping("/corrections")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<CorrectionDto.Correction> submit(Principal principal, @Valid @RequestBody CorrectionDto.Submit request) {
        return ApiResponse.success(corrections.submit(subject(principal.getName()), request));
    }
}