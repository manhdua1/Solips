package com.pandora.coreservice.controller;

import com.pandora.coreservice.config.SecurityConfig;
import com.pandora.coreservice.repo.UserRepository;
import com.pandora.coreservice.security.AccountSession;
import com.pandora.coreservice.dto.CorrectionDto;
import com.pandora.coreservice.dto.AttendancePinDto;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.security.JwtService;
import com.pandora.coreservice.service.AttendanceAccountService;
import com.pandora.coreservice.service.AttendanceCorrectionService;
import com.pandora.coreservice.service.AttendanceHistoryService;
import com.pandora.coreservice.service.AttendancePinService;
import com.pandora.coreservice.service.AttendanceReportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import static com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome.APPROVED;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({AttendanceAccountController.class, OwnAttendanceController.class, ManagerAttendanceController.class,
        AttendancePinController.class, AttendanceReportController.class})
@Import({SecurityConfig.class, JwtService.class})
@TestPropertySource(properties = "JWT_SIGNING_KEY=" + CrudSecurityMvcTest.TEST_SIGNING_KEY_BASE64)
class WeekSevenAttendanceMvcTest {
    @MockitoBean
    private UserRepository userRepository;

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
        @MockitoBean AttendancePinService pins;
        @MockitoBean AttendanceReportService reports;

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
        verify(accounts).setLink(new AccountSession(SUBJECT, 0), TARGET, SUBJECT);
        verify(accounts).setLink(new AccountSession(SUBJECT, 0), TARGET, null);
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

    @Test
    void pinSetupIsAdminOnlyAndNeverReturnsCredential() throws Exception {
        var path = "/api/admin/attendance/pins/" + TARGET;
        var body = "{\"pin\":\"005219\"}";
        mvc.perform(put(path).contentType(APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(put(path).contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Manager))).andExpect(status().isForbidden());
        mvc.perform(put(path).contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Admin))).andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(pins).setup(TARGET, new AttendancePinDto.Setup("005219"));
    }

    @Test
    void kioskReceiptsRequireADeviceKeyNotAnAdminBearer() throws Exception {
        var path = "/api/kiosk/attendance/pin";
        var body = """
                {"pin":"005219","employeeCode":"E01","workDate":"2026-11-24","period":"MORNING",
                 "checkIn":"2026-11-24T01:00:00Z","checkOut":"2026-11-24T05:00:00Z"}
                """;
        when(pins.submit(isNull(), any())).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        doReturn(new AttendancePinDto.Receipt(TARGET, "PENDING")).when(pins).submit(eq("device-key"), any());
        when(pins.result("device-key", TARGET)).thenReturn(new AttendancePinDto.Receipt(TARGET, "PENDING"));
        mvc.perform(post(path).contentType(APPLICATION_JSON).content(body)
                .header(AUTHORIZATION, token(Role.Admin))).andExpect(status().isUnauthorized());
        mvc.perform(post(path).contentType(APPLICATION_JSON).content(body).header(DeviceDto.KEY_HEADER, "device-key"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.result.receiptId").value(TARGET.toString()))
                .andExpect(jsonPath("$.result.status").value("PENDING")).andExpect(jsonPath("$.result.employeeId").doesNotExist());
        mvc.perform(get(path + "/result/" + TARGET).header(DeviceDto.KEY_HEADER, "device-key"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.status").value("PENDING"));
    }

    @Test
    void reportEndpointsAreAdminOnlyAndParseIsoMonth() throws Exception {
        var path = "/api/admin/attendance/reports/month";
        var month = YearMonth.of(2026, 11);
        when(reports.month(month, null)).thenReturn(new AttendanceReportService.Month(month,
                new AttendanceReportService.Totals(0, 0, 0, 0, 0, 0, 0), List.of()));
        mvc.perform(get(path).param("month", "2026-11")).andExpect(status().isUnauthorized());
        mvc.perform(get(path + ".xlsx").param("month", "2026-11").header(AUTHORIZATION, token(Role.Employee)))
                .andExpect(status().isForbidden());
        mvc.perform(get(path).param("month", "2026-11").header(AUTHORIZATION, token(Role.Admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.month").value("2026-11"));
        mvc.perform(get(path + ".csv").param("month", "2026-11").header(AUTHORIZATION, token(Role.Admin)))
                .andExpect(status().isOk()).andExpect(content().contentType("text/csv;charset=UTF-8"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"attendance-2026-11.csv\""));
    }

    private String token(Role role) {
        var user = new User(SUBJECT, "test", "unused", role, true);
        AccountSessionFixture.accept(userRepository, user);
        return "Bearer " + jwt.generateToken(user);
    }
}