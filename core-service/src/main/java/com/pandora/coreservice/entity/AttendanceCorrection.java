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
@Table(name = "attendance_corrections", indexes = @Index(name = "ix_correction_assignment", columnList = "assignment_id"))
public class AttendanceCorrection {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assignment_id", nullable = false, updatable = false)
    private ShiftAssignment assignment;

    @Column(updatable = false)
    private UUID submittedBy;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "submitted_device_id", updatable = false)
    private KioskDevice submittedDevice;

    @Column(nullable = false, updatable = false, columnDefinition = "datetime(6)")
    private Instant submittedAt;

    @Column(nullable = false, updatable = false, columnDefinition = "datetime(6)")
    private Instant checkIn;

    @Column(nullable = false, updatable = false, columnDefinition = "datetime(6)")
    private Instant checkOut;

    @Column(nullable = false, updatable = false, length = 500)
    private String reason;

    public AttendanceCorrection(ShiftAssignment assignment, UUID submittedBy, Instant submittedAt,
                                Instant checkIn, Instant checkOut, String reason) {
        this.assignment = assignment;
        this.submittedBy = submittedBy;
        this.submittedAt = submittedAt;
        this.checkIn = checkIn;
        this.checkOut = checkOut;
        this.reason = reason;
    }

    public static AttendanceCorrection fromKiosk(ShiftAssignment assignment, KioskDevice device, Instant submittedAt,
                                                  Instant checkIn, Instant checkOut) {
        var correction = new AttendanceCorrection(assignment, null, submittedAt, checkIn, checkOut, "Kiosk PIN fallback");
        correction.submittedDevice = device;
        return correction;
    }
}