package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.Shift;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;
import java.util.UUID;

public interface ShiftRepository extends JpaRepository<Shift, UUID> {
    Page<Shift> findByDeletedAtIsNull(Pageable pageable);

    Optional<Shift> findByIdAndDeletedAtIsNull(UUID id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<Shift> findForReferenceByIdAndDeletedAtIsNull(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Shift> findForUpdateByIdAndDeletedAtIsNull(UUID id);
}