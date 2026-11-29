package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.util.function.Function;

final class AttendancePages {
    private AttendancePages() {
    }

    static PageRequest request(int page, int size, String... properties) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        return PageRequest.of(page, size, Sort.by(properties));
    }

    static <T, R> PageResponse<R> response(Page<T> page, Function<T, R> mapper) {
        return new PageResponse<>(page.map(mapper).getContent(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }
}