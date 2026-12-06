package com.pandora.coreservice.service;

import com.pandora.coreservice.audit.SecurityAudit;
import com.pandora.coreservice.dto.DeviceDto;
import com.pandora.coreservice.dto.PageResponse;
import com.pandora.coreservice.entity.KioskDevice;
import com.pandora.coreservice.exception.AppException;
import com.pandora.coreservice.exception.ErrorCode;
import com.pandora.coreservice.repo.KioskDeviceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class KioskDeviceService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String KEY_PREFIX = "kiosk_";
    private static final Pattern KEY_FORMAT = Pattern.compile(KEY_PREFIX + "[A-Za-z0-9_-]{43}");

    private final KioskDeviceRepository devices;
    private final Clock attendanceClock;
    private final SecurityAudit audit;

    @Transactional
    public DeviceDto.Issued create(UUID actorId, DeviceDto.Create input) {
        KioskDevice device = new KioskDevice();
        device.setName(input.name().strip());
        String code = input.deviceCode() == null ? "DEV-" + UUID.randomUUID() : input.deviceCode().strip();
        if (code.isEmpty()) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        device.setDeviceCode(code);
        device.setCreatedAt(attendanceClock.instant());
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String rawKey = KEY_PREFIX + secret;
        device.setKeyHash(hash(rawKey));
        device = devices.saveAndFlush(device);
        audit.committedMutation(SecurityAudit.Action.DEVICE_CREATE, actorId, device.getId(), SecurityAudit.Outcome.SUCCESS);
        return new DeviceDto.Issued(device.getId(), device.getDeviceCode(), device.getName(), device.getStatus(),
                device.getCreatedAt(), rawKey, secret);
    }

    public PageResponse<DeviceDto.View> list(int page, int size) {
        return AttendancePages.response(devices.findAll(AttendancePages.request(page, size, "createdAt", "id")),
                KioskDeviceService::view);
    }

    public DeviceDto.View get(UUID id) {
        return view(devices.findById(id).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND)));
    }

    @Transactional
    public DeviceDto.View rename(UUID actorId, UUID id, DeviceDto.Rename input) {
        KioskDevice device = forUpdate(id);
        String name = input.name().strip();
        boolean changed = !name.equals(device.getName());
        device.setName(name);
        audit.committedMutation(SecurityAudit.Action.DEVICE_RENAME, actorId, id,
                changed ? SecurityAudit.Outcome.SUCCESS : SecurityAudit.Outcome.NO_CHANGE);
        return view(device);
    }

    @Transactional
    public DeviceDto.View revoke(UUID actorId, UUID id) {
        KioskDevice device = forUpdate(id);
        boolean changed = device.getStatus() == KioskDevice.Status.ACTIVE;
        if (changed) {
            device.setStatus(KioskDevice.Status.REVOKED);
            device.setRevokedAt(attendanceClock.instant());
        }
        audit.committedMutation(SecurityAudit.Action.DEVICE_REVOKE, actorId, id,
                changed ? SecurityAudit.Outcome.SUCCESS : SecurityAudit.Outcome.NO_CHANGE);
        return view(device);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public KioskDevice requireActive(String rawKey) {
        return requireActive(rawKey, false);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public KioskDevice requireActiveForUpdate(String rawKey) {
        return requireActive(rawKey, true);
    }

    private KioskDevice requireActive(String rawKey, boolean writeLock) {
        if (rawKey == null || !KEY_FORMAT.matcher(rawKey).matches()) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        String keyHash = hash(rawKey);
        KioskDevice device = (writeLock ? devices.findForUpdateByKeyHash(keyHash) : devices.findByKeyHash(keyHash))
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (device.getStatus() != KioskDevice.Status.ACTIVE) {
            throw new AppException(ErrorCode.ACCESS_DENIED);
        }
        return device;
    }

    private KioskDevice forUpdate(UUID id) {
        return devices.findForUpdateById(id).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private static DeviceDto.View view(KioskDevice device) {
        return new DeviceDto.View(device.getId(), device.getDeviceCode(), device.getName(), device.getStatus(),
                device.getCreatedAt(), device.getRevokedAt());
    }

    private static String hash(String rawKey) {
        // A 256-bit random credential supports indexed lookup without a password KDF.
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(rawKey.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}