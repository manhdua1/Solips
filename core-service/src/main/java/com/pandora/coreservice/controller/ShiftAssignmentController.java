package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.AssignmentRequest;
import com.pandora.coreservice.dto.AssignmentResponse;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.service.ShiftAssignmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;

import static org.springframework.format.annotation.DateTimeFormat.ISO.DATE;

@RestController
@RequestMapping("/api/admin/assignments")
@RequiredArgsConstructor
public class ShiftAssignmentController {
    private final ShiftAssignmentService assignments;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AssignmentResponse> create(@Valid @RequestBody AssignmentRequest request) {
        return ApiResponse.success(assignments.create(request));
    }

    @GetMapping
    public ApiResponse<PageResponse<AssignmentResponse>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) UUID employeeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate date,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DATE) LocalDate toDate) {
        return ApiResponse.success(assignments.list(page, size, employeeId, date, fromDate, toDate));
    }

    @GetMapping("/{id}")
    public ApiResponse<AssignmentResponse> get(@PathVariable UUID id) {
        return ApiResponse.success(assignments.get(id));
    }

    @PutMapping("/{id}")
    public ApiResponse<AssignmentResponse> update(@PathVariable UUID id, @Valid @RequestBody AssignmentRequest request) {
        return ApiResponse.success(assignments.update(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable UUID id) {
        assignments.cancel(id);
        return ApiResponse.success(null);
    }
}