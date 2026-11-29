package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.HolidayRequest;
import com.pandora.coreservice.dto.HolidayResponse;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.service.HolidayService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/holidays")
@RequiredArgsConstructor
public class HolidayController {
    private final HolidayService holidays;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<HolidayResponse> create(@Valid @RequestBody HolidayRequest request) {
        return ApiResponse.success(holidays.create(request));
    }

    @GetMapping
    public ApiResponse<PageResponse<HolidayResponse>> list(@RequestParam(defaultValue = "0") int page,
                                                           @RequestParam(defaultValue = "20") int size,
                                                           @RequestParam(required = false) Integer year) {
        return ApiResponse.success(holidays.list(page, size, year));
    }

    @GetMapping("/{id}")
    public ApiResponse<HolidayResponse> get(@PathVariable UUID id) {
        return ApiResponse.success(holidays.get(id));
    }

    @PutMapping("/{id}")
    public ApiResponse<HolidayResponse> update(@PathVariable UUID id, @Valid @RequestBody HolidayRequest request) {
        return ApiResponse.success(holidays.update(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable UUID id) {
        holidays.delete(id);
        return ApiResponse.success(null);
    }
}