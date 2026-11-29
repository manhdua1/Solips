package com.pandora.coreservice.controller;

import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.service.AttendanceAccountService;
import com.pandora.coreservice.service.AttendanceAccountService.Link;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/users/{userId}/employee-link")
@RequiredArgsConstructor
public class AttendanceAccountController {
    private final AttendanceAccountService accounts;

    public record LinkRequest(@NotNull UUID employeeId) {}

    @GetMapping
    public ApiResponse<Link> get(@PathVariable UUID userId) {
        return ApiResponse.success(accounts.link(userId));
    }

    @PutMapping
    public ApiResponse<Link> set(@PathVariable UUID userId, @Valid @RequestBody LinkRequest request) {
        return ApiResponse.success(accounts.setLink(userId, request.employeeId()));
    }

    @DeleteMapping
    public ApiResponse<Link> remove(@PathVariable UUID userId) {
        return ApiResponse.success(accounts.setLink(userId, null));
    }
}