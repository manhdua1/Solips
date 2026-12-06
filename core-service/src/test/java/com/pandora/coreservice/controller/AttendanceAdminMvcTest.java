package com.pandora.coreservice.controller;

import com.pandora.coreservice.config.SecurityConfig;
import com.pandora.coreservice.repo.UserRepository;
import com.pandora.coreservice.dto.*;
import com.pandora.coreservice.entity.AssignmentStatus;
import com.pandora.coreservice.entity.Role;
import com.pandora.coreservice.entity.ShiftType;
import com.pandora.coreservice.entity.User;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.security.JwtService;
import com.pandora.coreservice.service.HolidayService;
import com.pandora.coreservice.service.ShiftAssignmentService;
import com.pandora.coreservice.service.ShiftService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({ShiftController.class, ShiftAssignmentController.class, HolidayController.class})
@Import({SecurityConfig.class, JwtService.class})
@TestPropertySource(properties = "JWT_SIGNING_KEY=" + CrudSecurityMvcTest.TEST_SIGNING_KEY_BASE64)
class AttendanceAdminMvcTest {
    @MockitoBean
    private UserRepository userRepository;

    private static final String BASE = "/api/admin/";
    private static final UUID ID = UUID.randomUUID();
    private static final LocalDate DATE = LocalDate.of(2026, 12, 25);
    private static final Instant START = Instant.parse("2026-12-25T00:00:00Z");
    private static final String SHIFT_BODY = """
            {"name":"Morning","shiftType":"MORNING","scheduledStartTime":"08:00:00","scheduledEndTime":"12:00:00"}
            """;
    private static final String HOLIDAY_BODY = """
            {"holidayDate":"2026-12-25","name":"Company holiday","description":"Office closed"}
            """;

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @MockitoBean ShiftService shifts;
    @MockitoBean ShiftAssignmentService assignments;
    @MockitoBean HolidayService holidays;

    @ParameterizedTest
    @ValueSource(strings = {"shifts", "assignments", "holidays"})
    void protectsExactCollectionAndItemRoutesForEveryMethod(String resource) throws Exception {
        String collection = BASE + resource;
        String item = collection + "/" + ID;
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT, HttpMethod.DELETE)) {
            String path = method == HttpMethod.POST || method == HttpMethod.GET ? collection : item;
            mvc.perform(request(method, path)).andExpect(status().isUnauthorized());
            for (Role role : List.of(Role.Manager, Role.Employee)) {
                mvc.perform(request(method, path).header("Authorization", token(role))).andExpect(status().isForbidden());
            }
        }
        mvc.perform(get(item).header("Authorization", token(Role.Manager))).andExpect(status().isForbidden());
        mvc.perform(get(item)).andExpect(status().isUnauthorized());
        mvc.perform(get(collection + "-other").header("Authorization", token(Role.Manager)))
                .andExpect(result -> assertInstanceOf(NoResourceFoundException.class, result.getResolvedException()));
        mvc.perform(get(item + "/extra").header("Authorization", token(Role.Manager)))
                .andExpect(result -> assertInstanceOf(NoResourceFoundException.class, result.getResolvedException()));
        verifyNoInteractions(shifts, assignments, holidays);
    }

    @Test
    void shiftCrudUsesEnvelopeAndPagingDefaults() throws Exception {
        String auth = token(Role.Admin);
        var row = new ShiftResponse(ID, "Morning", ShiftType.MORNING, LocalTime.of(8, 0), LocalTime.NOON, 5, 60, 60);
        when(shifts.create(any())).thenReturn(row);
        when(shifts.get(ID)).thenReturn(row);
        when(shifts.update(eq(ID), any())).thenReturn(row);
        when(shifts.list(0, 20)).thenReturn(new PageResponse<>(List.of(row), 0, 20, 1, 1));
        mvc.perform(post(BASE + "shifts").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(SHIFT_BODY))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.shiftType").value("MORNING"));
        mvc.perform(get(BASE + "shifts").header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.size").value(20)).andExpect(jsonPath("$.result.totalElements").value(1));
        mvc.perform(get(BASE + "shifts/{id}", ID).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.name").value("Morning"));
        mvc.perform(put(BASE + "shifts/{id}", ID).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(SHIFT_BODY))
                .andExpect(status().isOk());
        mvc.perform(delete(BASE + "shifts/{id}", ID).header("Authorization", auth)).andExpect(status().isOk());
        verify(shifts).delete(ID);
    }

    @Test
    void assignmentBindsFiltersAndSerializesSnapshot() throws Exception {
        String auth = token(Role.Admin);
        var row = new AssignmentResponse(ID, ID, "EMP1", "Employee", ID, "Morning", DATE, ShiftType.MORNING,
                AssignmentStatus.ASSIGNED, LocalTime.of(8, 0), LocalTime.NOON, 300, START, START.plusSeconds(3600), false);
        String body = "{\"employeeId\":\"" + ID + "\",\"shiftId\":\"" + ID + "\",\"assignmentDate\":\"" + DATE + "\"}";
        when(assignments.create(new AssignmentRequest(ID, ID, DATE, null))).thenReturn(row);
        when(assignments.list(1, 5, ID, DATE, DATE.minusDays(1), DATE.plusDays(1)))
                .thenReturn(new PageResponse<>(List.of(row), 1, 5, 6, 2));
        mvc.perform(post(BASE + "assignments").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.result.windowStartUtc").value(START.toString()))
                .andExpect(jsonPath("$.result.frozen").value(false)).andExpect(jsonPath("$.result.snapshotGraceSeconds").value(300));
        mvc.perform(get(BASE + "assignments").header("Authorization", auth).param("page", "1").param("size", "5")
                        .param("employeeId", ID.toString()).param("date", DATE.toString())
                        .param("fromDate", DATE.minusDays(1).toString()).param("toDate", DATE.plusDays(1).toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.content[0].status").value("ASSIGNED"));
        when(assignments.get(ID)).thenReturn(row);
        mvc.perform(get(BASE + "assignments/{id}", ID).header("Authorization", auth)).andExpect(status().isOk());
        when(assignments.update(ID, new AssignmentRequest(null, ID, DATE, null))).thenReturn(row);
        mvc.perform(put(BASE + "assignments/{id}", ID).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"shiftId\":\"" + ID + "\",\"assignmentDate\":\"" + DATE + "\"}"))
                .andExpect(status().isOk());
        doThrow(new AppException(ErrorCode.ASSIGNMENT_FROZEN)).when(assignments).cancel(ID);
        mvc.perform(delete(BASE + "assignments/{id}", ID).header("Authorization", auth))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1021));
    }

    @Test
    void holidayCrudAndDuplicateConflict() throws Exception {
        String auth = token(Role.Admin);
        var row = new HolidayResponse(ID, DATE, "Company holiday", "Office closed", START);
        var input = new HolidayRequest(DATE, "Company holiday", "Office closed");
        when(holidays.create(input)).thenReturn(row).thenThrow(new DataIntegrityViolationException("duplicate"));
        when(holidays.get(ID)).thenReturn(row);
        when(holidays.update(ID, input)).thenReturn(row);
        when(holidays.list(0, 20, 2026)).thenReturn(new PageResponse<>(List.of(row), 0, 20, 1, 1));
        mvc.perform(post(BASE + "holidays").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(HOLIDAY_BODY))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.result.holidayDate").value(DATE.toString()));
        mvc.perform(post(BASE + "holidays").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(HOLIDAY_BODY))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(1006));
        mvc.perform(get(BASE + "holidays").header("Authorization", auth).param("year", "2026"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.content[0].createdAt").value(START.toString()));
        mvc.perform(get(BASE + "holidays/{id}", ID).header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(put(BASE + "holidays/{id}", ID).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(HOLIDAY_BODY))
                .andExpect(status().isOk());
        mvc.perform(delete(BASE + "holidays/{id}", ID).header("Authorization", auth)).andExpect(status().isOk());
        verify(holidays).delete(ID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"name\":\"\"", "\"windowBeforeMinutes\":1441", "\"graceMinutes\":1.5",
            "\"shiftType\":0", "\"shiftType\":\"NIGHT\""})
    void rejectsInvalidShiftInputs(String invalidField) throws Exception {
        String key = invalidField.substring(0, invalidField.indexOf(':'));
        String body = SHIFT_BODY.replaceAll(key + ":\"[^\"]*\",?", "").strip();
        body = body.substring(0, body.length() - 1) + "," + invalidField + "}";
        mvc.perform(post(BASE + "shifts").header("Authorization", token(Role.Admin)).contentType(MediaType.APPLICATION_JSON)
                        .content(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(1004));
        verifyNoInteractions(shifts);
    }

    private String token(Role role) {
        var user = new User(ID, "test", "unused", role, true);
        AccountSessionFixture.accept(userRepository, user);
        return "Bearer " + jwt.generateToken(user);
    }
}