package com.pandora.coreservice.service;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.dto.LoginRequest;
import com.pandora.coreservice.dto.LoginResponse;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.UserRepository;
import com.pandora.coreservice.security.JwtService;
import com.pandora.coreservice.security.SecurityRequestLimits;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static com.pandora.coreservice.audit.SecurityAudit.Action.LOGIN;
import static com.pandora.coreservice.audit.SecurityAudit.Outcome;

@Service
public class AuthService {
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final SecurityRequestLimits limits;
    private final String dummyHash;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, JwtService jwtService,
                       SecurityRequestLimits limits) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.limits = limits;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    public LoginResponse login(LoginRequest request) {
        var user = SecurityAudit.attempt(LOGIN, null, null,
                () -> userRepository.findByUsername(request.getUsername()).orElse(null));
        UUID id = user == null ? null : user.getId();
        boolean locked = id != null && SecurityAudit.attempt(LOGIN, null, id, () -> limits.accountLocked(id));
        boolean usableAccount = !locked && user != null && user.isEnabled() && user.getPasswordHash() != null;
        boolean acceptablePassword = request.getPassword().getBytes(StandardCharsets.UTF_8).length <= 72;
        // Use a real BCrypt check on denied paths without comparing against a locked or missing account's hash.
        String password = acceptablePassword ? request.getPassword() : "not-a-valid-password";
        String hash = usableAccount && acceptablePassword ? user.getPasswordHash() : dummyHash;
        boolean matches = SecurityAudit.attempt(LOGIN, null, id, () -> passwordEncoder.matches(password, hash));
        if (locked) throw denied(id, Outcome.LOCKED);
        if (id == null) throw denied(null, Outcome.INVALID_CREDENTIALS);
        boolean valid = usableAccount && acceptablePassword && matches;
        var decision = SecurityAudit.attempt(LOGIN, null, id, () -> limits.finishCredentialCheck(id, valid));
        if (decision == SecurityRequestLimits.CredentialDecision.LOCKED) throw denied(id, Outcome.LOCKED);
        if (decision == SecurityRequestLimits.CredentialDecision.NEWLY_LOCKED) throw denied(id, Outcome.LOCK_CREATED);
        if (!valid) throw denied(id, Outcome.INVALID_CREDENTIALS);
        if (decision != SecurityRequestLimits.CredentialDecision.UNLOCKED) {
            SecurityAudit.record(LOGIN, null, id, Outcome.UNAVAILABLE);
            throw new AppException(ErrorCode.SECURITY_ENFORCEMENT_UNAVAILABLE);
        }

        String token = SecurityAudit.attempt(LOGIN, id, id, () -> jwtService.generateToken(user));
        SecurityAudit.record(LOGIN, id, id, Outcome.SUCCESS);
        return new LoginResponse(token, jwtService.getTokenType(), jwtService.getExpiresIn());
    }

    private static AppException denied(UUID id, Outcome outcome) {
        SecurityAudit.record(LOGIN, null, id, outcome);
        return new AppException(ErrorCode.INVALID_CREDENTIALS);
    }
}
