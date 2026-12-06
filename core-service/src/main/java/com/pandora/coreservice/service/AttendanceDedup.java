package com.pandora.coreservice.service;

import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AttendanceDedup {
    static final Duration WINDOW = Duration.ofSeconds(60);
    private final StringRedisTemplate redis;

    public void reserve(UUID employeeId, UUID requestId) {
        final Boolean reserved;
        try {
            reserved = redis.opsForValue().setIfAbsent("solips:attendance:scan:" + employeeId,
                    requestId.toString(), WINDOW);
        } catch (DataAccessException | IllegalStateException e) {
            throw new AppException(ErrorCode.ATTENDANCE_DEDUP_UNAVAILABLE);
        }
        if (reserved == null) {
            throw new AppException(ErrorCode.ATTENDANCE_DEDUP_UNAVAILABLE);
        }
        if (!reserved) {
            throw new AppException(ErrorCode.ATTENDANCE_DUPLICATE);
        }
    }
}