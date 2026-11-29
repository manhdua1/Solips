package com.pandora.coreservice.controller;

import com.pandora.coreservice.config.SecurityConfig;
import com.pandora.coreservice.dto.CorrectionDto;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.security.JwtService;
import com.pandora.coreservice.service.AttendanceAccountService;
import com.pandora.coreservice.service.AttendanceCorrectionService;
import com.pandora.coreservice.service.AttendanceHistoryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome.APPROVED;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({AttendanceAccountController.class, OwnAttendanceController.class, ManagerAttendanceController.class})
@Import({SecurityConfig.class, JwtService.class})
@TestPropertySource(properties = "JWT_SIGNING_KEY=" + CrudSecurityMvcTest.TEST_SIGNING_KEY_BASE64)
class WeekSevenAttendanceMvcTest {
    private static final UUID SUBJECT = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();
    private static final String LINK = "/api/admin/users/" + TARGET + "/employee-link";
    private static final String OWN = "/api/attendance/me";
    private static final String MANAGED = "/api/manager/attendance/corrections";

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @MockitoBean AttendanceAccountService accounts;
    @MockitoBean AttendanceHistoryService history;
    @MockitoBean AttendanceCorrectionService corrections;

    @Test
    void ownHistoryUsesAuthenticatedSubjectEvenWithForeignEmployeeParameter() throws Exception {
        mvc.perform(get(OWN + "/daily")).andExpect(status().isUnauthorized());
        mvc.perform(get(OWN + "/daily").param("employeeId", TARGET.toString())
                .header(AUTHORIZATION, token(Role.Employee))).andExpect(status().isOk());
        verify(history).ownDaily(SUBJECT, 0, 20, null, null, null);
    }

    @Test
    void adminAloneCanSetOrClearLinks() throws Exception {
        String body = "{\"employeeId\":\"" + SUBJECT + "\"}";
        mvc.perform(put(LINK).contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Manager))).andExpect(status().isForbidden());
        mvc.perform(put(LINK).contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Admin))).andExpect(status().isOk());
        mvc.perform(delete(LINK).header(AUTHORIZATION, token(Role.Admin))).andExpect(status().isOk());
        verify(accounts).setLink(TARGET, SUBJECT);
        verify(accounts).setLink(TARGET, null);
    }

    @Test
    void employeeSubmissionValidatesPayloadAndUsesSubject() throws Exception {
        String body = """
                {"assignmentId":"%s","checkIn":"2026-11-24T01:00:00Z",
                 "checkOut":"2026-11-24T05:00:00Z","reason":"Missed check-out"}
                """.formatted(TARGET);
        mvc.perform(post(OWN + "/corrections").contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Manager))).andExpect(status().isForbidden());
        mvc.perform(post(OWN + "/corrections").contentType(APPLICATION_JSON).content("{}")
                .header(AUTHORIZATION, token(Role.Employee))).andExpect(status().isBadRequest());
        mvc.perform(post(OWN + "/corrections").contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Employee))).andExpect(status().isCreated());
        verify(corrections).submit(SUBJECT, new CorrectionDto.Submit(TARGET, Instant.parse("2026-11-24T01:00:00Z"),
                Instant.parse("2026-11-24T05:00:00Z"), "Missed check-out"));
        verifyNoMoreInteractions(corrections);
    }

    @Test
    void managerAloneCanReviewUsingTheirOwnSubject() throws Exception {
        String body = "{\"outcome\":\"APPROVED\",\"reason\":\"Verified\"}";
        String path = MANAGED + "/" + TARGET + "/decision";
        mvc.perform(post(path).contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Admin))).andExpect(status().isForbidden());
        mvc.perform(post(path).contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Manager))).andExpect(status().isOk());
        verify(corrections).review(SUBJECT, TARGET, new CorrectionDto.Review(APPROVED, "Verified"));
        verifyNoMoreInteractions(corrections);
    }

    private String token(Role role) {
        return "Bearer " + jwt.generateToken(new User(SUBJECT, "test", "unused", role, true));
    }
}