package com.pandora.coreservice.repo;

import com.pandora.coreservice.entity.AttendanceCorrectionDecision;
import com.pandora.coreservice.entity.AttendanceCorrectionDecision.Outcome;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AttendanceCorrectionDecisionRepository extends Repository<AttendanceCorrectionDecision, UUID> {
    AttendanceCorrectionDecision save(AttendanceCorrectionDecision decision);

    boolean existsById(UUID id);

    Optional<AttendanceCorrectionDecision> findById(UUID id);

    List<AttendanceCorrectionDecision> findByIdIn(Collection<UUID> ids);

    @Query("""
            select c.assignment.id as assignmentId, c.checkIn as checkIn, c.checkOut as checkOut
            from AttendanceCorrectionDecision d join d.correction c
            where c.assignment.id in :assignmentIds and d.outcome = :outcome
            """)
    List<EffectiveTimes> findEffectiveTimes(Collection<UUID> assignmentIds, Outcome outcome);

    interface EffectiveTimes {
        UUID getAssignmentId();
        Instant getCheckIn();
        Instant getCheckOut();
    }
}