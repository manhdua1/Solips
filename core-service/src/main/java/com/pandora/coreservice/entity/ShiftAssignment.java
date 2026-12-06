package com.pandora.coreservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "shift_assignments", indexes = {
        @Index(name = "ix_assignment_date_id", columnList = "assignment_date,id"),
        @Index(name = "ix_assignment_status_date", columnList = "status,assignment_date"),
        @Index(name = "ix_assignment_employee_date", columnList = "employee_id,status,assignment_date,period"),
        @Index(name = "ix_assignment_employee_window", columnList = "employee_id,status,window_end_utc")
})
public class ShiftAssignment {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "employee_id", nullable = false)
    private Employee employee;

    @Column(nullable = false)
    private String employeeCode;

    @Column(nullable = false)
    private String employeeName;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "shift_id", nullable = false)
    private Shift shift;

    @Column(nullable = false, length = 100)
    private String shiftName;

    @Column(name = "assignment_date", nullable = false)
    private LocalDate assignmentDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "period", nullable = false, length = 16)
    private ShiftType period;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private AssignmentStatus status = AssignmentStatus.ASSIGNED;

    @Column(nullable = false, secondPrecision = 6)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime snapshotStartTime;

    @Column(nullable = false, secondPrecision = 6)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime snapshotEndTime;

    @Column(nullable = false)
    private int snapshotGraceSeconds;

    @Column(nullable = false, columnDefinition = "datetime(6)")
    private Instant windowStartUtc;

    @Column(name = "window_end_utc", nullable = false, columnDefinition = "datetime(6)")
    private Instant windowEndUtc;
}