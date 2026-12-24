package com.chronis.bookmark.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "event_audit_log")
public class EventAuditLogEntity {

    @Id
    private UUID id;

    @Column(name = "trace_id", nullable = false, length = 64)
    private String traceId;

    @Column(name = "device_id")
    private UUID deviceId;

    @Column(name = "owner_id")
    private UUID ownerId;

    @Column(name = "client_event_id")
    private UUID clientEventId;

    @Column(name = "event_type", nullable = false, length = 60)
    private String eventType;

    @Column(nullable = false, length = 30)
    private String outcome;

    @Column
    private String details;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected EventAuditLogEntity() {
    }

    public EventAuditLogEntity(
            UUID id,
            String traceId,
            UUID deviceId,
            UUID ownerId,
            UUID clientEventId,
            String eventType,
            String outcome,
            String details,
            Instant createdAt) {
        this.id = id;
        this.traceId = traceId;
        this.deviceId = deviceId;
        this.ownerId = ownerId;
        this.clientEventId = clientEventId;
        this.eventType = eventType;
        this.outcome = outcome;
        this.details = details;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getTraceId() {
        return traceId;
    }

    public UUID getDeviceId() {
        return deviceId;
    }

    public UUID getOwnerId() {
        return ownerId;
    }

    public UUID getClientEventId() {
        return clientEventId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getOutcome() {
        return outcome;
    }

    public String getDetails() {
        return details;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
