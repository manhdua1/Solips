package com.pandora.coreservice.service;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.entity.Employee;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.UserRepository;
import com.pandora.coreservice.security.AccountSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AttendanceAccountService {
    private final UserRepository users;
    private final EmployeeRepository employees;
    private final SecurityAudit audit;

    public record Link(UUID userId, UUID employeeId) {}

    @Transactional(readOnly = true)
    public Link link(UUID userId) {
        return view(users.findById(userId).orElseThrow(AttendanceAccountService::notFound));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Link setLink(AccountSession session, UUID userId, UUID employeeId) {
        var user = lockAdminMutation(session, userId);
        var employee = employeeId == null ? null : employeeForLink(employeeId, userId);
        boolean changed = !Objects.equals(view(user).employeeId(), employeeId);
        if (changed) {
            user.setEmployee(employee);
            user.revokeSessions();
        }
        audit.committedMutation(SecurityAudit.Action.ACCOUNT_EMPLOYEE_LINK, session.userId(), userId,
                changed ? SecurityAudit.Outcome.SUCCESS : SecurityAudit.Outcome.NO_CHANGE);
        return view(user);
    }

    User lockAdminMutation(AccountSession session, UUID id) {
        UUID actorId = session.userId();
        // Lock users in UUID order, then employees if needed. Recheck after waiting on the actor lock.
        var earlierTarget = id.compareTo(actorId) < 0 ? users.findForUpdateById(id) : null;
        var actor = users.findForUpdateById(actorId).orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (!actor.isEnabled() || actor.getSessionVersion() != session.version()) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        if (actor.getRole() != Role.Admin) {
            throw new AppException(ErrorCode.ACCESS_DENIED);
        }
        if (id.equals(actorId)) {
            return actor;
        }
        var target = earlierTarget != null ? earlierTarget : users.findForUpdateById(id);
        return target.orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    // The employee lock serializes additions to this link with other assignments and employee deletion.
    Employee employeeForLink(UUID employeeId, UUID currentUserId) {
        var employee = employees.findActiveByIdForUpdate(employeeId)
                .orElseThrow(AttendanceAccountService::notFound);
        boolean linked = currentUserId == null ? users.existsByEmployeeId(employeeId)
                : users.existsByEmployeeIdAndIdNot(employeeId, currentUserId);
        if (linked) {
            throw new AppException(ErrorCode.DUPLICATE_RESOURCE);
        }
        return employee;
    }

    // Called inside the attendance transaction so writes can hold the link stable through commit.
    Employee requireEmployee(UUID userId, Role role, boolean lock) {
        var account = (lock ? users.findForReferenceById(userId) : users.findById(userId))
                .orElseThrow(AttendanceAccountService::denied);
        if (!account.isEnabled() || (role != null && account.getRole() != role) || account.getEmployee() == null) {
            throw denied();
        }
        UUID employeeId = account.getEmployee().getId();
        return (lock ? employees.findActiveByIdForReference(employeeId)
                : employees.findByIdAndDeletedAtIsNull(employeeId)).orElseThrow(AttendanceAccountService::denied);
    }

    public static UUID subject(String subject) {
        try {
            if (subject != null) {
                var id = UUID.fromString(subject);
                if (id.toString().equalsIgnoreCase(subject)) {
                    return id;
                }
            }
        } catch (IllegalArgumentException ignored) {
            // A non-account subject cannot use account-scoped attendance routes.
        }
        throw denied();
    }

    private static Link view(User user) {
        return new Link(user.getId(), user.getEmployee() == null ? null : user.getEmployee().getId());
    }

    private static AppException denied() {
        return new AppException(ErrorCode.ACCESS_DENIED);
    }

    private static AppException notFound() {
        return new AppException(ErrorCode.RESOURCE_NOT_FOUND);
    }
}