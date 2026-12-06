package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.Holiday;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface HolidayRepository extends JpaRepository<Holiday, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Holiday> findForUpdateById(UUID id);

    Page<Holiday> findByHolidayDateBetween(LocalDate from, LocalDate to, Pageable pageable);

    List<Holiday> findByHolidayDateIn(Collection<LocalDate> dates);
}