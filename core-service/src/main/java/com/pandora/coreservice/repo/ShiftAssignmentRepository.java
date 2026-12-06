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
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ShiftAssignmentRepository extends JpaRepository<ShiftAssignment, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ShiftAssignment> findForUpdateById(UUID id);

                @Lock(LockModeType.PESSIMISTIC_WRITE)
                @Query("""
                                                select a from ShiftAssignment a
                                                where a.employee.id = :employeeId and a.status = :status
                                                        and a.windowStartUtc <= :time and a.windowEndUtc >= :time
                                                """)
                List<ShiftAssignment> findOpenForUpdate(UUID employeeId, AssignmentStatus status, Instant time);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ShiftAssignment> findForUpdateByEmployeeIdAndAssignmentDateAndPeriodAndStatus(
            UUID employeeId, LocalDate assignmentDate, ShiftType period, AssignmentStatus status);

        Page<ShiftAssignment> findByEmployeeIdAndStatusAndWindowEndUtcBefore(UUID employeeId, AssignmentStatus status,
                                                                                                                                           Instant now, Pageable pageable);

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

                // A closed day is represented by its earliest assigned shift, whose ID remains stable after the window opens.
                String DAILY_ANCHOR = """
                                                from ShiftAssignment a
                                                where a.status = :status and a.assignmentDate < :today
                                                        and not exists (select 1 from ShiftAssignment b
                                                                where b.employee.id = a.employee.id and b.assignmentDate = a.assignmentDate and b.status = :status
                                                                        and (b.windowStartUtc < a.windowStartUtc or b.windowEndUtc >= :now))
                                                """;

                @Query("select a " + DAILY_ANCHOR + """
                                                        and (:employeeId is null or a.employee.id = :employeeId)
                                                        and (:fromDate is null or a.assignmentDate >= :fromDate)
                                                        and (:toDate is null or a.assignmentDate <= :toDate)
                                                """)
                Page<ShiftAssignment> findDailyAnchors(AssignmentStatus status, LocalDate today, Instant now, UUID employeeId,
                                                                                                                                                                         LocalDate fromDate, LocalDate toDate, Pageable pageable);

                @Query("select a " + DAILY_ANCHOR + " and a.id = :id")
                Optional<ShiftAssignment> findDailyAnchor(AssignmentStatus status, LocalDate today, Instant now, UUID id);

                @Query("""
                                                select b from ShiftAssignment b, ShiftAssignment a
                                                where a.id in :anchors and b.employee.id = a.employee.id and b.assignmentDate = a.assignmentDate
                                                        and b.status = :status
                                                """)
                List<ShiftAssignment> findDailyShifts(Collection<UUID> anchors, AssignmentStatus status);
}