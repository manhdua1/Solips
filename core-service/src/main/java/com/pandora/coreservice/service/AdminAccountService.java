package com.pandora.coreservice.service;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.dto.AccountDto;
import com.pandora.coreservice.dto.AccountDto.Account;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.UserRepository;
import com.pandora.coreservice.security.AccountSession;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AdminAccountService {
    private final UserRepository users;
    private final AttendanceAccountService links;
    private final PasswordEncoder passwords;
    private final SecurityAudit audit;

    @Transactional(readOnly = true)
    public PageResponse<Account> list(UUID actorId, int page, int size) {
        return AttendancePages.response(users.findAll(AttendancePages.request(page, size, "id")),
                user -> view(user, actorId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Account create(AccountSession session, AccountDto.Create request) {
        String username = request.getUsername().strip();
        if (username.isBlank() || username.length() > 255) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        String passwordHash = encode(request.getPassword());
        links.lockAdminMutation(session, session.userId());
        if (users.existsByUsername(username)) {
            throw new AppException(ErrorCode.DUPLICATE_RESOURCE);
        }
        var account = new User(null, username, passwordHash, request.getRole(), true);
        if (request.getEmployeeId() != null) {
            account.setEmployee(links.employeeForLink(request.getEmployeeId(), null));
        }
        var created = users.saveAndFlush(account);
        audit.committedMutation(SecurityAudit.Action.ACCOUNT_CREATE, session.userId(), created.getId(),
                SecurityAudit.Outcome.SUCCESS);
        return view(created, session.userId());
    }

    @Transactional
    public Account patch(AccountSession session, UUID id, AccountDto.Patch request) {
        var role = request.getRole();
        var enabled = request.getEnabled();
        if (role == null && enabled == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var account = links.lockAdminMutation(session, id);
        if (id.equals(session.userId()) && (Boolean.FALSE.equals(enabled) || (role != null && role != Role.Admin))) {
            throw new AppException(ErrorCode.ACCESS_DENIED);
        }
        boolean roleChanged = role != null && role != account.getRole();
        boolean enabledChanged = enabled != null && enabled != account.isEnabled();
        if (roleChanged) {
            account.setRole(role);
        }
        if (enabledChanged) {
            account.setEnabled(enabled);
        }
        if (roleChanged || enabledChanged) {
            account.revokeSessions();
        }
        audit.committedMutation(SecurityAudit.Action.ACCOUNT_UPDATE, session.userId(), id,
                roleChanged || enabledChanged ? SecurityAudit.Outcome.SUCCESS : SecurityAudit.Outcome.NO_CHANGE);
        return view(account, session.userId());
    }

    @Transactional
    public void resetPassword(AccountSession session, UUID id, AccountDto.ResetPassword request) {
        String hash = encode(request.getNewPassword());
        var account = links.lockAdminMutation(session, id);
        account.setPasswordHash(hash);
        account.revokeSessions();
        audit.committedMutation(SecurityAudit.Action.ACCOUNT_PASSWORD_RESET, session.userId(), id,
                SecurityAudit.Outcome.SUCCESS);
    }

    private String encode(String password) {
        if (password == null || password.isBlank() || password.codePointCount(0, password.length()) < 8
                || password.indexOf('\0') >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(password)
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        return passwords.encode(password);
    }

    private static Account view(User user, UUID actorId) {
        var employee = user.getEmployee();
        return new Account(user.getId(), user.getUsername(), user.getRole(), user.isEnabled(),
                employee == null ? null : employee.getId(), Objects.equals(user.getId(), actorId));
    }
}
