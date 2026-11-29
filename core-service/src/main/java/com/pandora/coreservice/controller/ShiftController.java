package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.dto.ShiftRequest;
import com.pandora.coreservice.dto.ShiftResponse;
import com.pandora.coreservice.service.ShiftService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/shifts")
@RequiredArgsConstructor
public class ShiftController {
    private final ShiftService shifts;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ShiftResponse> create(@Valid @RequestBody ShiftRequest request) {
        return ApiResponse.success(shifts.create(request));
    }

    @GetMapping
    public ApiResponse<PageResponse<ShiftResponse>> list(@RequestParam(defaultValue = "0") int page,
                                                         @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(shifts.list(page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<ShiftResponse> get(@PathVariable UUID id) {
        return ApiResponse.success(shifts.get(id));
    }

    @PutMapping("/{id}")
    public ApiResponse<ShiftResponse> update(@PathVariable UUID id, @Valid @RequestBody ShiftRequest request) {
        return ApiResponse.success(shifts.update(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable UUID id) {
        shifts.delete(id);
        return ApiResponse.success(null);
    }
}