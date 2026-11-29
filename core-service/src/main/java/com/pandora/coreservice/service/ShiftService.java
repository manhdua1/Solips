package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.dto.ShiftRequest;
import com.pandora.coreservice.dto.ShiftResponse;
import com.pandora.coreservice.entity.Shift;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.ShiftRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ShiftService {
    private final ShiftRepository shifts;
    private final Clock attendanceClock;

    @Transactional
    public ShiftResponse create(ShiftRequest request) {
        Shift shift = new Shift();
        apply(shift, request);
        return response(shifts.save(shift));
    }

    public PageResponse<ShiftResponse> list(int page, int size) {
        return AttendancePages.response(shifts.findByDeletedAtIsNull(AttendancePages.request(page, size, "id")),
                ShiftService::response);
    }

    public ShiftResponse get(UUID id) {
        return response(shifts.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND)));
    }

    @Transactional
    public ShiftResponse update(UUID id, ShiftRequest request) {
        Shift shift = forUpdate(id);
        apply(shift, request);
        return response(shift);
    }

    @Transactional
    public void delete(UUID id) {
        forUpdate(id).setDeletedAt(attendanceClock.instant());
    }

    private Shift forUpdate(UUID id) {
        return shifts.findForUpdateByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private static void apply(Shift shift, ShiftRequest request) {
        LocalTime start = request.scheduledStartTime().truncatedTo(ChronoUnit.MICROS);
        LocalTime end = request.scheduledEndTime().truncatedTo(ChronoUnit.MICROS);
        int grace = request.graceMinutes() == null ? shift.getGraceMinutes() : request.graceMinutes();
        if (Duration.between(start, end).compareTo(Duration.ofMinutes(grace)) <= 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        shift.setName(request.name().strip());
        shift.setShiftType(request.shiftType());
        shift.setScheduledStartTime(start);
        shift.setScheduledEndTime(end);
        shift.setGraceMinutes(grace);
        if (request.windowBeforeMinutes() != null) {
            shift.setWindowBeforeMinutes(request.windowBeforeMinutes());
        }
        if (request.windowAfterMinutes() != null) {
            shift.setWindowAfterMinutes(request.windowAfterMinutes());
        }
    }

    private static ShiftResponse response(Shift shift) {
        return new ShiftResponse(shift.getId(), shift.getName(), shift.getShiftType(), shift.getScheduledStartTime(),
                shift.getScheduledEndTime(), shift.getGraceMinutes(), shift.getWindowBeforeMinutes(),
                shift.getWindowAfterMinutes());
    }
}