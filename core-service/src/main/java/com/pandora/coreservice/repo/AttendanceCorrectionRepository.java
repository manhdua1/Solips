package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.AttendanceCorrection;
import com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AttendanceCorrectionRepository extends Repository<AttendanceCorrection, UUID> {
    AttendanceCorrection save(AttendanceCorrection correction);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<AttendanceCorrection> findForUpdateById(UUID id);

    Optional<AttendanceCorrection> findByIdAndSubmittedDeviceId(UUID id, UUID deviceId);

    Page<AttendanceCorrection> findByAssignmentEmployeeId(UUID employeeId, Pageable pageable);

    @Query("""
            select c from AttendanceCorrection c join c.assignment.employee e join e.department d
            where d.manager.id = :managerId and d.deletedAt is null and e.deletedAt is null
                and e.id <> :managerId and (c.submittedBy is null or c.submittedBy <> :userId)
            """)
    Page<AttendanceCorrection> findManaged(UUID managerId, UUID userId, Pageable pageable);

    @Query("""
            select c from AttendanceCorrection c left join AttendanceCorrectionDecision d on d.correction = c
            where c.assignment.id = :assignmentId and (d.id is null or d.outcome = :approved)
            """)
    List<AttendanceCorrection> findBlocking(UUID assignmentId, Outcome approved);
}