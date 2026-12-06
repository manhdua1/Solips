package com.pandora.coreservice.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "security_audit_event", indexes = @Index(name = "idx_security_audit_occurred", columnList = "occurred_at"))
public class SecurityAuditEvent {
    @Id
    @Column(length = 36, nullable = false, updatable = false)
    private String id;
    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;
    @Column(length = 32, nullable = false, updatable = false)
    private String action;
    @Column(name = "actor_id", length = 36, updatable = false)
    private String actorId;
    @Column(name = "target_id", length = 36, updatable = false)
    private String targetId;
    @Column(name = "correlation_id", length = 36, nullable = false, updatable = false)
    private String correlationId;
    @Column(length = 24, nullable = false, updatable = false)
    private String outcome;

    protected SecurityAuditEvent() {}

    SecurityAuditEvent(SecurityAudit.Action action, UUID actor, UUID target, UUID correlationId, SecurityAudit.Outcome outcome) {
        this.id = UUID.randomUUID().toString();
        this.occurredAt = Instant.now();
        this.action = action.name();
        this.actorId = actor == null ? null : actor.toString();
        this.targetId = target == null ? null : target.toString();
        this.correlationId = correlationId.toString();
        this.outcome = outcome.name();
    }
}
