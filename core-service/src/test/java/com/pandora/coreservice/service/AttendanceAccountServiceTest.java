package com.pandora.coreservice.service;

import com.pandora.coreservice.entity.Employee;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.UserRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AttendanceAccountServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final AttendanceAccountService accounts = new AttendanceAccountService(users, employees);
    private final User user = new User(UUID.randomUUID(), "test", "unused", Role.Employee, true);
    private final Employee employee = new Employee();

    @Test
    void setsExclusiveLinkAndClearsWithoutChangingAccountIdentity() {
        employee.setId(UUID.randomUUID());
        when(users.findForUpdateById(user.getId())).thenReturn(Optional.of(user));
        when(employees.findActiveByIdForUpdate(employee.getId())).thenReturn(Optional.of(employee));
        when(users.existsByEmployeeIdAndIdNot(employee.getId(), user.getId())).thenReturn(true, false);
        assertEquals(ErrorCode.DUPLICATE_RESOURCE, assertThrows(AppException.class,
                () -> accounts.setLink(user.getId(), employee.getId())).getErrorCode());
        assertNull(user.getEmployee());
        assertEquals(employee.getId(), accounts.setLink(user.getId(), employee.getId()).employeeId());
        assertSame(employee, user.getEmployee());
        assertNull(accounts.setLink(user.getId(), null).employeeId());
        assertNull(user.getEmployee());
        assertEquals(Role.Employee, user.getRole());
    }

    @Test
    void deniesUnlinkedDisabledDeletedAndRoleChangedAccounts() {
        employee.setId(UUID.randomUUID());
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        when(users.findForReferenceById(user.getId())).thenReturn(Optional.of(user));
        assertDenied(null, false);
        user.setEmployee(employee);
        user.setEnabled(false);
        assertDenied(null, false);
        user.setEnabled(true);
        assertDenied(Role.Manager, true);
        assertDenied(null, false);
        when(employees.findByIdAndDeletedAtIsNull(employee.getId())).thenReturn(Optional.of(employee));
        assertSame(employee, accounts.requireEmployee(user.getId(), null, false));
    }

    private void assertDenied(Role role, boolean lock) {
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(AppException.class,
                () -> accounts.requireEmployee(user.getId(), role, lock)).getErrorCode());
    }
}