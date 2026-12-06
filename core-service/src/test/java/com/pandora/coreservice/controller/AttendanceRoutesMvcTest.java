package com.pandora.coreservice.controller;

import com.pandora.coreservice.config.SecurityConfig;
import com.pandora.coreservice.repo.UserRepository;
import com.pandora.coreservice.dto.AttendanceDto;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.entity.KioskDevice.Status;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.security.JwtService;
import com.pandora.coreservice.service.AttendanceHistoryService;
import com.pandora.coreservice.service.KioskAttendanceService;
import com.pandora.coreservice.service.KioskDeviceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({KioskDeviceController.class, KioskAttendanceController.class, AttendanceHistoryController.class})
@Import({SecurityConfig.class, JwtService.class})
@TestPropertySource(properties = "JWT_SIGNING_KEY=" + CrudSecurityMvcTest.TEST_SIGNING_KEY_BASE64)
class AttendanceRoutesMvcTest {
    @MockitoBean
    private UserRepository userRepository;

    private static final String DEVICES = "/api/admin/devices";
    private static final String HISTORY = "/api/admin/attendance";
    private static final String KIOSK = "/api/kiosk/attendance";
    private static final String KEY = "test-only-key";
    private static final UUID ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00Z");
    private static final LocalDate DATE = LocalDate.parse("2026-11-29");

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @MockitoBean KioskDeviceService devices;
    @MockitoBean KioskAttendanceService kiosk;
    @MockitoBean AttendanceHistoryService history;

    @Test
    void restrictsDeviceAndHistoryRoutesToAdmin() throws Exception {
        for (String path : List.of(DEVICES, DEVICES + "/" + ID, HISTORY + "/daily", HISTORY + "/daily/" + ID,
                HISTORY + "/logs", HISTORY + "/logs/" + ID)) {
            mvc.perform(get(path).header(DeviceDto.KEY_HEADER, KEY)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).header("Authorization", token(Role.Manager))).andExpect(status().isForbidden());
        }
        mvc.perform(post(DEVICES + "/" + ID + "/revoke").header("Authorization", token(Role.Employee)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(devices, history);
    }

    @Test
    void creationIsNoStoreAndBothRevocationRoutesOmitCredentials() throws Exception {
        when(devices.create(any(UUID.class), eq(new DeviceDto.Create("Front door", null)))).thenReturn(
                new DeviceDto.Issued(ID, "DEV-1", "Front door", Status.ACTIVE, NOW, "issued-key", "issued-secret"));
        mvc.perform(post(DEVICES).header("Authorization", token(Role.Admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Front door\"}"))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.result.rawKey").value("issued-key"))
                .andExpect(jsonPath("$.result.secret").value("issued-secret"));

        when(devices.revoke(any(UUID.class), eq(ID))).thenReturn(new DeviceDto.View(ID, "DEV-1", "Front door", Status.REVOKED, NOW, NOW));
        for (var request : List.of(delete(DEVICES + "/" + ID), post(DEVICES + "/" + ID + "/revoke"))) {
            mvc.perform(request.header("Authorization", token(Role.Admin))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.status").value("REVOKED"))
                    .andExpect(jsonPath("$.result.rawKey").doesNotExist())
                    .andExpect(jsonPath("$.result.secret").doesNotExist());
        }
    }

    @Test
    void deviceStatusAndReceiptUseKeyAndNeverExposeEmployeeData() throws Exception {
        when(kiosk.status(null)).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get(KIOSK + "/status").header("Authorization", token(Role.Admin)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(1002));
        when(kiosk.status(KEY)).thenReturn(new DeviceDto.KioskStatus(ID, "DEV-1", "Front door", Status.ACTIVE, false));
        mvc.perform(get(KIOSK + "/status").header(DeviceDto.KEY_HEADER, KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.writeEnabled").value(false));
        when(kiosk.result(KEY, ID)).thenReturn(new DeviceDto.Receipt(true, "SUCCESS", ID, NOW));
        mvc.perform(get(KIOSK + "/result/" + ID).header(DeviceDto.KEY_HEADER, KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(4)).andExpect(jsonPath("$.result.requestId").value(ID.toString()));
        when(kiosk.submit(eq(KEY), eq(ID), any())).thenThrow(new AppException(ErrorCode.ATTENDANCE_WRITE_DISABLED));
        for (String path : List.of(KIOSK, KIOSK + "/scan")) {
            mvc.perform(multipart(path).file(new MockMultipartFile("image", "test.webp", "image/webp", new byte[]{1}))
                            .param("requestId", ID.toString()).param("clientCaptureTime", NOW.toString())
                            .header(DeviceDto.KEY_HEADER, KEY))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(1031));
        }
    }

    @Test
    void forwardsTypedFiltersForHistoryLists() throws Exception {
        when(history.daily(0, 20, ID, DATE, null, null)).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
        when(history.logs(0, 20, ID, ID, ID, NOW, NOW)).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
        mvc.perform(get(HISTORY + "/daily").param("employeeId", ID.toString()).param("date", DATE.toString())
                        .header("Authorization", token(Role.Admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.totalElements").value(0));
        mvc.perform(get(HISTORY + "/logs").param("employeeId", ID.toString()).param("deviceId", ID.toString())
                        .param("assignmentId", ID.toString()).param("fromTime", NOW.toString()).param("toTime", NOW.toString())
                        .header("Authorization", token(Role.Admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.totalElements").value(0));
        verify(history).daily(0, 20, ID, DATE, null, null);
        verify(history).logs(0, 20, ID, ID, ID, NOW, NOW);
    }

        @Test
        void allowsKioskKeyPreflightOnlyOnKioskAttendanceRoutes() throws Exception {
                for (String path : List.of(KIOSK, KIOSK + "/scan")) {
                        mvc.perform(options(path).header(HttpHeaders.ORIGIN, "http://localhost:5173")
                                                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                                                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, DeviceDto.KEY_HEADER))
                                        .andExpect(status().isOk())
                                        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString(DeviceDto.KEY_HEADER)));
                }
                mvc.perform(options(DEVICES).header(HttpHeaders.ORIGIN, "http://localhost:5173")
                                                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                                                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, DeviceDto.KEY_HEADER))
                                .andExpect(status().isForbidden());
        }

        @Test
        void logDetailExposesAuditMetadataOnlyToAdmin() throws Exception {
                when(history.log(ID)).thenReturn(new AttendanceDto.Log(ID, ID, "EMP-1", "Example Employee", ID,
                                ID, "DEV-1", NOW, .9, .8, "a".repeat(64), NOW));
                mvc.perform(get(HISTORY + "/logs/" + ID).header("Authorization", token(Role.Admin)))
                                .andExpect(status().isOk()).andExpect(jsonPath("$.result.length()").value(12))
                                .andExpect(jsonPath("$.result.employeeFullName").value("Example Employee"))
                                .andExpect(jsonPath("$.result.livenessScore").value(.9))
                                .andExpect(jsonPath("$.result.frameSha256").value("a".repeat(64)))
                                .andExpect(jsonPath("$.result.requestId").doesNotExist());
        }

    private String token(Role role) {
        var user = new User(ID, "test", "unused", role, true);
        AccountSessionFixture.accept(userRepository, user);
        return "Bearer " + jwt.generateToken(user);
    }
}