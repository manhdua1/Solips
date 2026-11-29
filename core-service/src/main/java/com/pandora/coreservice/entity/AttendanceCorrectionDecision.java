package com.pandora.coreservice.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.UUID;

@Getter
@Entity
@Immutable
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "attendance_correction_decisions")
public class AttendanceCorrectionDecision {
    public enum Outcome { APPROVED, REJECTED }

    @Id
    private UUID id;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "correction_id", nullable = false, updatable = false)
    private AttendanceCorrection correction;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private Outcome outcome;

    @Column(nullable = false, updatable = false)
    private UUID reviewedBy;

    @Column(nullable = false, updatable = false)
    private UUID departmentId;

    @Column(nullable = false, updatable = false, columnDefinition = "datetime(6)")
    private Instant reviewedAt;

    @Column(nullable = false, updatable = false, length = 500)
    private String reason;

    public AttendanceCorrectionDecision(AttendanceCorrection correction, Outcome outcome, UUID reviewedBy,
                                        UUID departmentId, Instant reviewedAt, String reason) {
        this.correction = correction;
        this.outcome = outcome;
        this.reviewedBy = reviewedBy;
        this.departmentId = departmentId;
        this.reviewedAt = reviewedAt;
        this.reason = reason;
    }
}