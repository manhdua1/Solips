package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.AttendanceDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.service.AttendanceHistoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.springframework.format.annotation.DateTimeFormat.ISO.DATE;

@RestController
@RequestMapping("/api/admin/attendance")
@RequiredArgsConstructor
public class AttendanceHistoryController {
    private final AttendanceHistoryService history;

    @GetMapping("/daily")
    public ApiResponse<PageResponse<AttendanceDto.Daily>> daily(
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) UUID employeeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate date,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate toDate) {
        return ApiResponse.success(history.daily(page, size, employeeId, date, fromDate, toDate));
    }

    @GetMapping("/daily/{id}")
    public ApiResponse<AttendanceDto.Daily> daily(@PathVariable UUID id) {
        return ApiResponse.success(history.daily(id));
    }

    @GetMapping("/logs")
    public ApiResponse<PageResponse<AttendanceDto.Log>> logs(
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) UUID employeeId, @RequestParam(required = false) UUID deviceId,
            @RequestParam(required = false) UUID assignmentId,
            @RequestParam(required = false) Instant fromTime, @RequestParam(required = false) Instant toTime) {
        return ApiResponse.success(history.logs(page, size, employeeId, deviceId, assignmentId, fromTime, toTime));
    }

    @GetMapping("/logs/{id}")
    public ApiResponse<AttendanceDto.Log> log(@PathVariable UUID id) {
        return ApiResponse.success(history.log(id));
    }
}