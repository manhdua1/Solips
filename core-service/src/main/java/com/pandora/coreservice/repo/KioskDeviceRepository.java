package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.KioskDevice;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;
import java.util.UUID;

public interface KioskDeviceRepository extends JpaRepository<KioskDevice, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<KioskDevice> findForUpdateById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<KioskDevice> findByKeyHash(String keyHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<KioskDevice> findForUpdateByKeyHash(String keyHash);
}