package com.pandora.coreservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "employees")
public class Employee {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "code", nullable = false, unique = true)
    private String code;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    @Column(name = "email", nullable = false, unique = true)
    private String email;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "department_id")
    private Department department;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private EmployeeStatus status = EmployeeStatus.ACTIVE;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "face_revision", nullable = false)
    private Long faceRevision = 0L;

    @Column(length = 60)
    private String attendancePinHash;

    @Column(nullable = false, columnDefinition = "integer default 0")
    private int attendancePinAttempts;

    private Long attendancePinWindow;

    public Employee(UUID id, String code, String fullName, String email, Department department,
                    EmployeeStatus status, Instant deletedAt, Long faceRevision) {
        this.id = id;
        this.code = code;
        this.fullName = fullName;
        this.email = email;
        this.department = department;
        this.status = status;
        this.deletedAt = deletedAt;
        this.faceRevision = faceRevision;
    }

    public Employee(UUID id, String code, String fullName, String email, Department department, EmployeeStatus status, Instant deletedAt) {
        this(id, code, fullName, email, department, status, deletedAt, 0L);
    }

    public Long getFaceRevision() {
        return faceRevision != null ? faceRevision : 0L;
    }
}
