package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.HolidayRequest;
import com.pandora.coreservice.dto.HolidayResponse;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.entity.Holiday;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.HolidayRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class HolidayService {
    private final HolidayRepository holidays;
    private final Clock attendanceClock;

    @Transactional
    public HolidayResponse create(HolidayRequest request) {
        Instant now = attendanceClock.instant();
        requireFuture(request.holidayDate(), LocalDate.ofInstant(now, attendanceClock.getZone()));
        Holiday holiday = new Holiday();
        holiday.setCreatedAt(now);
        apply(holiday, request);
        return response(holidays.save(holiday));
    }

    public PageResponse<HolidayResponse> list(int page, int size, Integer year) {
        var pageable = AttendancePages.request(page, size, "holidayDate", "id");
        if (year == null) {
            return AttendancePages.response(holidays.findAll(pageable), HolidayService::response);
        }
        if (year < 1970 || year > 9999) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        return AttendancePages.response(holidays.findByHolidayDateBetween(
                LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), pageable), HolidayService::response);
    }

    public HolidayResponse get(UUID id) {
        return response(holidays.findById(id).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND)));
    }

    @Transactional
    public HolidayResponse update(UUID id, HolidayRequest request) {
        Holiday holiday = forUpdate(id);
        LocalDate today = LocalDate.now(attendanceClock);
        requireMutable(holiday, today);
        requireFuture(request.holidayDate(), today);
        apply(holiday, request);
        return response(holiday);
    }

    @Transactional
    public void delete(UUID id) {
        Holiday holiday = forUpdate(id);
        requireMutable(holiday, LocalDate.now(attendanceClock));
        holidays.delete(holiday);
    }

    private Holiday forUpdate(UUID id) {
        return holidays.findForUpdateById(id).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private static void requireMutable(Holiday holiday, LocalDate today) {
        if (!holiday.getHolidayDate().isAfter(today)) {
            throw new AppException(ErrorCode.HOLIDAY_FROZEN);
        }
    }

    private static void requireFuture(LocalDate date, LocalDate today) {
        if (!date.isAfter(today) || date.getYear() > 9999) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
    }

    private static void apply(Holiday holiday, HolidayRequest request) {
        holiday.setHolidayDate(request.holidayDate());
        holiday.setName(request.name().strip());
        holiday.setDescription(request.description());
    }

    private static HolidayResponse response(Holiday holiday) {
        return new HolidayResponse(holiday.getId(), holiday.getHolidayDate(), holiday.getName(),
                holiday.getDescription(), holiday.getCreatedAt());
    }
}