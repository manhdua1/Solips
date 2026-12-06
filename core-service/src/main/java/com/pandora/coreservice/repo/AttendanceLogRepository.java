package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.AttendanceLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AttendanceLogRepository extends JpaRepository<AttendanceLog, UUID> {
    interface ReceiptSource {
        UUID getDeviceId();
        Instant getScanTime();
    }

    @Query("select l.device.id as deviceId, l.scanTime as scanTime from AttendanceLog l where l.requestId = :requestId")
    Optional<ReceiptSource> findReceipt(UUID requestId);

        boolean existsByAssignmentEmployeeIdAndScanTimeGreaterThanAndScanTimeLessThan(
            UUID employeeId, Instant earliestExclusive, Instant latestExclusive);

    @EntityGraph(attributePaths = {"assignment", "device"})
    @Query("""
            select l from AttendanceLog l
            where (:employeeId is null or l.assignment.employee.id = :employeeId)
              and (:deviceId is null or l.device.id = :deviceId)
              and (:assignmentId is null or l.assignment.id = :assignmentId)
              and (:fromTime is null or l.scanTime >= :fromTime)
              and (:toTime is null or l.scanTime <= :toTime)
            """)
    Page<AttendanceLog> search(UUID employeeId, UUID deviceId, UUID assignmentId, Instant fromTime,
                               Instant toTime, Pageable pageable);

    interface ScanTimeSource {
        UUID getAssignmentId();
        Instant getScanTime();
    }

    @Query("""
            select l.assignment.id as assignmentId, l.scanTime as scanTime from AttendanceLog l
            where l.assignment.id in :assignmentIds order by l.scanTime
            """)
    List<ScanTimeSource> findScanTimes(Collection<UUID> assignmentIds);
}