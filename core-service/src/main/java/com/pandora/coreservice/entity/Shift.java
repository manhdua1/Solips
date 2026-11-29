package com.pandora.coreservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalTime;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "shifts")
public class Shift {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ShiftType shiftType;

    @Column(nullable = false, secondPrecision = 6)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime scheduledStartTime;

    @Column(nullable = false, secondPrecision = 6)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime scheduledEndTime;

    @Column(nullable = false)
    private int graceMinutes = 5;

    @Column(nullable = false)
    private int windowBeforeMinutes = 60;

    @Column(nullable = false)
    private int windowAfterMinutes = 60;

    private Instant deletedAt;
}