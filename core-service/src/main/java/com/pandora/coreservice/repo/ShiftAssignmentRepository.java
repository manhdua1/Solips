package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.AssignmentStatus;
import com.pandora.coreservice.entity.ShiftAssignment;
import com.pandora.coreservice.entity.ShiftType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

public interface ShiftAssignmentRepository extends JpaRepository<ShiftAssignment, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ShiftAssignment> findForUpdateById(UUID id);

    @Query("""
            select a from ShiftAssignment a
            where (:employeeId is null or a.employee.id = :employeeId)
              and (:fromDate is null or a.assignmentDate >= :fromDate)
              and (:toDate is null or a.assignmentDate <= :toDate)
            """)
    Page<ShiftAssignment> findSchedule(UUID employeeId, LocalDate fromDate, LocalDate toDate, Pageable pageable);

    @Query("""
            select count(a) from ShiftAssignment a
            where a.employee.id = :employeeId and a.status = :status
              and (:excludedId is null or a.id <> :excludedId)
              and ((a.assignmentDate = :date and a.period = :period)
                   or (a.windowStartUtc <= :end and a.windowEndUtc >= :start))
            """)
    long countConflicts(UUID employeeId, AssignmentStatus status, LocalDate date, ShiftType period,
                        Instant start, Instant end, UUID excludedId);
}