package com.pandora.coreservice.service;

import com.pandora.coreservice.entity.Employee;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AttendanceAccountService {
    private final UserRepository users;
    private final EmployeeRepository employees;

    public record Link(UUID userId, UUID employeeId) {}

    @Transactional(readOnly = true)
    public Link link(UUID userId) {
        return view(users.findById(userId).orElseThrow(AttendanceAccountService::notFound));
    }

    @Transactional
    public Link setLink(UUID userId, UUID employeeId) {
        var user = users.findForUpdateById(userId).orElseThrow(AttendanceAccountService::notFound);
        if (employeeId == null) {
            user.setEmployee(null);
        } else {
            var employee = employees.findActiveByIdForUpdate(employeeId)
                    .orElseThrow(AttendanceAccountService::notFound);
            if (users.existsByEmployeeIdAndIdNot(employeeId, userId)) {
                throw new AppException(ErrorCode.DUPLICATE_RESOURCE);
            }
            user.setEmployee(employee);
        }
        return view(user);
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