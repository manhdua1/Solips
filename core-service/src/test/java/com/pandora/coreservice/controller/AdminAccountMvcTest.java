package com.pandora.coreservice.controller;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.config.SecurityConfig;
import com.pandora.coreservice.security.SecurityRequestLimits;
import com.pandora.coreservice.entity.Employee;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.repo.EmployeeRepository;
import com.pandora.coreservice.repo.UserRepository;
import com.pandora.coreservice.security.JwtService;
import com.pandora.coreservice.service.AdminAccountService;
import com.pandora.coreservice.service.AttendanceAccountService;
import com.pandora.coreservice.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({AdminAccountController.class, AttendanceAccountController.class, AuthController.class})
@Import({SecurityConfig.class, JwtService.class, AdminAccountService.class, AttendanceAccountService.class,
        AuthService.class})
@TestPropertySource(properties = "JWT_SIGNING_KEY=" + CrudSecurityMvcTest.TEST_SIGNING_KEY_BASE64)
class AdminAccountMvcTest {
    @MockitoBean private SecurityRequestLimits limits;
    private static final String USERS = "/api/admin/users";
    private static final String PASSWORD = "test-passphrase";
    private static final UUID ADMIN_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID EMPLOYEE_ID = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @Autowired private MockMvc mvc;
    @Autowired private JwtService jwt;
    @Autowired private PasswordEncoder passwords;
    @MockitoBean private UserRepository users;
    @MockitoBean private EmployeeRepository employees;
    @MockitoBean private SecurityAudit audit;

    private final User admin = new User(ADMIN_ID, "admin", "unused", Role.Admin, true);
    private final User target = new User(USER_ID, "target", "unused", Role.Admin, true);
    private String adminToken;

    @BeforeEach
    void setUp() {
        when(limits.finishCredentialCheck(any(UUID.class), anyBoolean()))
                .thenReturn(SecurityRequestLimits.CredentialDecision.UNLOCKED);
        AccountSessionFixture.accept(users, admin);
        AccountSessionFixture.accept(users, target);
        when(users.findForUpdateById(ADMIN_ID)).thenReturn(Optional.of(admin));
        when(users.findForUpdateById(USER_ID)).thenReturn(Optional.of(target));
        adminToken = bearer(admin);
    }

    @Test
    void listsExactAccountEnvelopeAndRejectsStaleOrUnavailableAuthentication() throws Exception {
        var page = PageRequest.of(0, 20, Sort.by("id"));
        when(users.findAll(page)).thenReturn(new PageImpl<>(List.of(admin, target), page, 2));
        mvc.perform(get(USERS).header(AUTHORIZATION, adminToken)).andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":1000,"result":{"content":[
                            {"id":"%s","username":"admin","role":"Admin","enabled":true,"employeeId":null,"isSelf":true},
                            {"id":"%s","username":"target","role":"Admin","enabled":true,"employeeId":null,"isSelf":false}
                        ],"page":0,"size":20,"totalElements":2,"totalPages":1}}
                        """.formatted(ADMIN_ID, USER_ID), org.springframework.test.json.JsonCompareMode.STRICT));
        mvc.perform(get(USERS).param("size", "101").header(AUTHORIZATION, adminToken))
                .andExpect(status().isBadRequest());

        admin.setRole(Role.Manager);
        mvc.perform(get(USERS).header(AUTHORIZATION, adminToken)).andExpect(status().isForbidden());
        admin.setRole(Role.Admin);
        admin.revokeSessions();
        mvc.perform(get(USERS).header(AUTHORIZATION, adminToken)).andExpect(status().isUnauthorized());
        when(users.findSessionById(ADMIN_ID)).thenThrow(new DataAccessResourceFailureException("offline"));
        mvc.perform(get(USERS).header(AUTHORIZATION, bearer(admin))).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1002));
    }

    @Test
    void createsEnabledLinkedAccountWithOpaquePasswordAndRejectsConflicts() throws Exception {
        var employee = new Employee();
        employee.setId(EMPLOYEE_ID);
        when(employees.findActiveByIdForUpdate(EMPLOYEE_ID)).thenReturn(Optional.of(employee));
        when(users.saveAndFlush(any(User.class))).thenAnswer(invocation -> {
            User saved = invocation.getArgument(0);
            assertThat(saved.getPasswordHash()).isNotEqualTo(PASSWORD);
            assertThat(passwords.matches(PASSWORD, saved.getPasswordHash())).isTrue();
            saved.setId(USER_ID);
            return saved;
        });
        String body = """
                {"username":"  newcomer  ","password":"%s","role":"Manager","employeeId":"%s"}
                """.formatted(PASSWORD, EMPLOYEE_ID);
        mvc.perform(post(USERS).header(AUTHORIZATION, adminToken).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(content().json("""
                        {"code":1000,"result":{"id":"%s","username":"newcomer","role":"Manager",
                            "enabled":true,"employeeId":"%s","isSelf":false}}
                        """.formatted(USER_ID, EMPLOYEE_ID), org.springframework.test.json.JsonCompareMode.STRICT));
        when(users.existsByEmployeeId(EMPLOYEE_ID)).thenReturn(true);
        mvc.perform(post(USERS).header(AUTHORIZATION, adminToken).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
        when(users.existsByUsername("newcomer")).thenReturn(true);
        mvc.perform(post(USERS).header(AUTHORIZATION, adminToken).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
        verify(users, times(1)).saveAndFlush(any(User.class));
        verify(audit).committedMutation(SecurityAudit.Action.ACCOUNT_CREATE, ADMIN_ID, USER_ID, SecurityAudit.Outcome.SUCCESS);
        verifyNoMoreInteractions(audit);
    }

    @Test
    void protectsSelfAndRevokesOnlyForActualRoleOrStatusChanges() throws Exception {
        for (String body : List.of("{}", "{\"role\":null}", "{\"role\":0}", "{\"enabled\":\"true\"}", "{\"enabled\":null}")) {
            patchAccount(ADMIN_ID, body, 400);
        }
        patchAccount(ADMIN_ID, "{\"enabled\":false}", 403);
        patchAccount(ADMIN_ID, "{\"role\":\"Manager\"}", 403);
        when(users.findForUpdateById(ADMIN_ID)).thenReturn(Optional.of(
                new User(ADMIN_ID, "admin", "unused", Role.Admin, false)));
        patchAccount(USER_ID, "{\"enabled\":false}", 401);
        when(users.findForUpdateById(ADMIN_ID)).thenReturn(Optional.of(admin));
        patchAccount(USER_ID, "{\"role\":\"Admin\",\"enabled\":true}", 200);
        assertThat(target.getSessionVersion()).isZero();
        String oldToken = bearer(target);
        patchAccount(USER_ID, "{\"role\":\"Manager\",\"enabled\":false}", 200);
        assertThat(target.getSessionVersion()).isEqualTo(1);
        mvc.perform(get(USERS).header(AUTHORIZATION, bearer(target))).andExpect(status().isUnauthorized());
        patchAccount(USER_ID, "{\"enabled\":true}", 200);
        mvc.perform(get(USERS).header(AUTHORIZATION, oldToken)).andExpect(status().isUnauthorized());
        mvc.perform(get(USERS).header(AUTHORIZATION, bearer(target))).andExpect(status().isForbidden());
    }

    @Test
    void resetsPasswordWithinBcryptByteLimitAndRevokesPreviousToken() throws Exception {
        String oldToken = bearer(target);
        String oldPassword = "previous-passphrase";
        target.setPasswordHash(passwords.encode(oldPassword));
        when(users.findByUsername(target.getUsername())).thenReturn(Optional.of(target));
        putPassword("short", 400);
        putPassword("\u00e9".repeat(37), 400);
        assertThat(target.getSessionVersion()).isZero();
        putPassword("\u00e9".repeat(36), 204);
        assertThat(target.getSessionVersion()).isEqualTo(1);
        mvc.perform(get(USERS).header(AUTHORIZATION, oldToken)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                .content("{\"username\":\"target\",\"password\":\"" + oldPassword + "\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                .content("{\"username\":\"target\",\"password\":\"" + "\u00e9".repeat(36) + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.accessToken").isString());
    }

    private void patchAccount(UUID id, String body, int statusCode) throws Exception {
        mvc.perform(patch(USERS + "/{id}", id).header(AUTHORIZATION, adminToken)
                .contentType(APPLICATION_JSON).content(body)).andExpect(status().is(statusCode));
    }

    private void putPassword(String password, int statusCode) throws Exception {
        mvc.perform(put(USERS + "/{id}/password", USER_ID).header(AUTHORIZATION, adminToken)
                .contentType(APPLICATION_JSON).content("{\"newPassword\":\"" + password + "\"}"))
                .andExpect(status().is(statusCode)).andExpect(statusCode == 204 ? content().string("") : jsonPath("$.code").value(1004));
    }

    private String bearer(User user) {
        return "Bearer " + jwt.generateToken(user);
    }
}
