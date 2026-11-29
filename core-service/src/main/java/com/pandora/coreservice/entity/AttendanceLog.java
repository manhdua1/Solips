package com.pandora.coreservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "attendance_logs", indexes = {
        @Index(name = "ix_log_scan_time", columnList = "scan_time,id"),
        @Index(name = "ix_log_assignment_time", columnList = "assignment_id,scan_time"),
        @Index(name = "ix_log_device_time", columnList = "device_id,scan_time")
})
public class AttendanceLog {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, updatable = false)
    private UUID requestId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assignment_id", nullable = false, updatable = false)
    private ShiftAssignment assignment;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "device_id", nullable = false, updatable = false)
    private KioskDevice device;

    @Column(name = "scan_time", nullable = false, updatable = false)
    private Instant scanTime;

    @Column(nullable = false, updatable = false)
    private double livenessScore;

    @Column(nullable = false, updatable = false)
    private double matchScore;

    @Column(nullable = false, length = 64, updatable = false)
    private String frameSha256;

    @Column(length = 64, updatable = false)
    private String policyFingerprint;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;
}