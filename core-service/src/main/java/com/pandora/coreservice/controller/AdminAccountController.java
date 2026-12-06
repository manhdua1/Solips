package com.pandora.coreservice.controller;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.dto.AccountDto;
import com.pandora.coreservice.dto.AccountDto.Account;
import com.pandora.coreservice.dto.ApiResponse;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.security.AccountSession;
import com.pandora.coreservice.service.AdminAccountService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
public class AdminAccountController {
    private final AdminAccountService accounts;

    @GetMapping
    public ApiResponse<PageResponse<Account>> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(accounts.list(AccountSession.from(jwt).userId(), page, size));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Account> create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AccountDto.Create request) {
        var session = AccountSession.from(jwt);
        return ApiResponse.success(SecurityAudit.attempt(SecurityAudit.Action.ACCOUNT_CREATE, session.userId(), null,
                () -> accounts.create(session, request)));
    }

    @PatchMapping("/{id}")
    public ApiResponse<Account> patch(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Valid @RequestBody AccountDto.Patch request) {
        var session = AccountSession.from(jwt);
        return ApiResponse.success(SecurityAudit.attempt(SecurityAudit.Action.ACCOUNT_UPDATE, session.userId(), id,
                () -> accounts.patch(session, id, request)));
    }

    @PutMapping("/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Valid @RequestBody AccountDto.ResetPassword request) {
        var session = AccountSession.from(jwt);
        SecurityAudit.attempt(SecurityAudit.Action.ACCOUNT_PASSWORD_RESET, session.userId(), id, () -> {
            accounts.resetPassword(session, id, request);
            return null;
        });
    }
}
