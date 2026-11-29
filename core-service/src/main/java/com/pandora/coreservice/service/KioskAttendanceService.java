package com.pandora.coreservice.service;

import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.entity.KioskDevice;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.AttendanceLogRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
public class KioskAttendanceService {
    private final KioskDeviceService devices;
    private final AttendanceLogRepository logs;

    public DeviceDto.KioskStatus status(String key) {
        KioskDevice device = devices.requireActive(key);
        return new DeviceDto.KioskStatus(device.getId(), device.getDeviceCode(), device.getName(),
                device.getStatus(), false);
    }

    public DeviceDto.Receipt submit(String key, UUID requestId) {
        KioskDevice device = devices.requireActive(key);
        var receipt = logs.findReceipt(requestId);
        if (receipt.isEmpty()) {
            // There is no approved PAD/Redis write path. A configuration flag alone cannot open it.
            throw new AppException(ErrorCode.ATTENDANCE_WRITE_DISABLED);
        }
        return ownedReceipt(device, requestId, receipt.get(), ErrorCode.INVALID_REQUEST);
    }

    public DeviceDto.Receipt result(String key, UUID requestId) {
        KioskDevice device = devices.requireActive(key);
        var receipt = logs.findReceipt(requestId).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        return ownedReceipt(device, requestId, receipt, ErrorCode.RESOURCE_NOT_FOUND);
    }

    private static DeviceDto.Receipt ownedReceipt(KioskDevice device, UUID requestId,
                                                   AttendanceLogRepository.ReceiptSource receipt, ErrorCode notOwned) {
        if (!device.getId().equals(receipt.getDeviceId())) {
            throw new AppException(notOwned);
        }
        return new DeviceDto.Receipt(true, "SUCCESS", requestId, receipt.getScanTime());
    }
}