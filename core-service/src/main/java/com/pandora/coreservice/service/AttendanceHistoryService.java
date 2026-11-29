package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.AttendanceDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.entity.AttendanceLog;
import com.pandora.coreservice.entity.Holiday;
import com.pandora.coreservice.entity.ShiftAssignment;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.AttendanceCorrectionDecisionRepository;
import com.pandora.coreservice.repo.AttendanceLogRepository;
import com.pandora.coreservice.repo.HolidayRepository;
import com.pandora.coreservice.repo.ShiftAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.pandora.coreservice.entity.AssignmentStatus.ASSIGNED;
import static com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome.APPROVED;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AttendanceHistoryService {
    private final ShiftAssignmentRepository assignments;
    private final AttendanceLogRepository logs;
    private final HolidayRepository holidays;
    private final Clock attendanceClock;
    private final AttendanceAccountService accounts;
    private final AttendanceCorrectionDecisionRepository decisions;

    public PageResponse<AttendanceDto.Daily> ownDaily(UUID userId, int page, int size, LocalDate date,
                                                       LocalDate fromDate, LocalDate toDate) {
        var employee = accounts.requireEmployee(userId, null, false);
        return daily(page, size, employee.getId(), date, fromDate, toDate);
    }

    public PageResponse<AttendanceDto.Daily> daily(int page, int size, UUID employeeId, LocalDate date,
                                                   LocalDate fromDate, LocalDate toDate) {
        if (date != null) {
            fromDate = toDate = date;
        }
        validateRange(fromDate, toDate);
        var now = attendanceClock.instant();
        var anchors = assignments.findDailyAnchors(ASSIGNED, today(now), now, employeeId, fromDate, toDate,
                AttendancePages.request(page, size, "assignmentDate", "id"));
        var result = aggregate(anchors.getContent(), now);
        return AttendancePages.response(anchors, anchor -> result.get(anchor.getId()));
    }

    public AttendanceDto.Daily daily(UUID id) {
        var now = attendanceClock.instant();
        var anchor = assignments.findDailyAnchor(ASSIGNED, today(now), now, id)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        return aggregate(List.of(anchor), now).get(id);
    }

    List<AttendanceDto.Daily> reportRows(UUID employeeId, LocalDate fromDate, LocalDate toDate, int limit) {
        var now = attendanceClock.instant();
        var anchors = assignments.findDailyAnchors(ASSIGNED, today(now), now, employeeId, fromDate, toDate,
                PageRequest.of(0, limit + 1, Sort.by("assignmentDate", "employeeCode", "id"))).getContent();
        if (anchors.size() > limit) {
            throw new AppException(ErrorCode.REPORT_TOO_LARGE);
        }
        var rows = new ArrayList<AttendanceDto.Daily>(anchors.size());
        for (int start = 0; start < anchors.size(); start += 200) {
            var batch = anchors.subList(start, Math.min(start + 200, anchors.size()));
            var byId = aggregate(batch, now);
            batch.forEach(anchor -> rows.add(byId.get(anchor.getId())));
        }
        return List.copyOf(rows);
    }

    public PageResponse<AttendanceDto.Log> logs(int page, int size, UUID employeeId, UUID deviceId,
                                                UUID assignmentId, Instant fromTime, Instant toTime) {
        validateRange(fromTime, toTime);
        return AttendancePages.response(logs.search(employeeId, deviceId, assignmentId, fromTime, toTime,
                AttendancePages.request(page, size, "scanTime", "id")), AttendanceHistoryService::log);
    }

    public AttendanceDto.Log log(UUID id) {
        return log(logs.findById(id).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND)));
    }

    private Map<UUID, AttendanceDto.Daily> aggregate(List<ShiftAssignment> anchors, Instant now) {
        if (anchors.isEmpty()) {
            return Map.of();
        }
        var shifts = assignments.findDailyShifts(anchors.stream().map(ShiftAssignment::getId).toList(), ASSIGNED);
        var shiftIds = shifts.stream().map(ShiftAssignment::getId).toList();
        var effectiveTimes = decisions.findEffectiveTimes(shiftIds, APPROVED).stream().collect(Collectors.toMap(
            AttendanceCorrectionDecisionRepository.EffectiveTimes::getAssignmentId, Function.identity()));
        var scansByShift = logs.findScanTimes(shiftIds).stream()
                .collect(Collectors.groupingBy(AttendanceLogRepository.ScanTimeSource::getAssignmentId,
                        Collectors.mapping(AttendanceLogRepository.ScanTimeSource::getScanTime, Collectors.toList())));
        var holidaysByDate = holidays.findByHolidayDateIn(anchors.stream().map(ShiftAssignment::getAssignmentDate)
                .distinct().toList()).stream().map(Holiday::getHolidayDate).collect(Collectors.toSet());
        var totalsByDay = shifts.stream().collect(Collectors.toMap(AttendanceHistoryService::dayKey,
                shift -> {
                    var override = effectiveTimes.get(shift.getId());
                    var times = override == null ? scansByShift.getOrDefault(shift.getId(), List.of())
                        : List.of(override.getCheckIn(), override.getCheckOut());
                    return DailyAttendanceCalculator.shift(shift, times, attendanceClock.getZone(),
                        holidaysByDate.contains(shift.getAssignmentDate()));
                },
                DailyAttendanceCalculator.Totals::plus));
        return anchors.stream().collect(Collectors.toMap(ShiftAssignment::getId, anchor -> {
            var totals = totalsByDay.get(dayKey(anchor));
            return new AttendanceDto.Daily(anchor.getId(), anchor.getEmployee().getId(), anchor.getEmployeeCode(),
                    anchor.getEmployeeName(), anchor.getAssignmentDate(), totals.worked(), totals.late(), totals.early(),
                    totals.absent(), totals.missingOut(), holidaysByDate.contains(anchor.getAssignmentDate()), now);
        }));
    }

    private LocalDate today(Instant now) {
        return LocalDate.ofInstant(now, attendanceClock.getZone());
    }

    private record EmployeeDay(UUID employeeId, LocalDate date) {}

    private static EmployeeDay dayKey(ShiftAssignment assignment) {
        return new EmployeeDay(assignment.getEmployee().getId(), assignment.getAssignmentDate());
    }

    private static AttendanceDto.Log log(AttendanceLog row) {
        var assignment = row.getAssignment();
        var device = row.getDevice();
        return new AttendanceDto.Log(row.getId(), assignment.getEmployee().getId(), assignment.getEmployeeCode(),
                assignment.getEmployeeName(), assignment.getId(), device.getId(), device.getDeviceCode(),
                row.getScanTime(), row.getLivenessScore(), row.getMatchScore(), row.getFrameSha256(), row.getCreatedAt());
    }

    private static <T extends Comparable<? super T>> void validateRange(T start, T end) {
        if (start != null && end != null && start.compareTo(end) > 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
    }
}