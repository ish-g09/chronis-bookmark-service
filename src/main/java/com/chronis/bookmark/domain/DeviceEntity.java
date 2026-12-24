package com.chronis.bookmark.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "devices")
public class DeviceEntity {

    @Id
    private UUID id;

    @Column(name = "owner_id", nullable = false)
    private UUID ownerId;

    @Column(name = "hardware_serial", nullable = false, unique = true, length = 100)
    private String hardwareSerial;

    @Column(name = "firmware_version", nullable = false, length = 50)
    private String firmwareVersion;

    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DeviceStatus status;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected DeviceEntity() {
    }

    public DeviceEntity(
            UUID id,
            UUID ownerId,
            String hardwareSerial,
            String firmwareVersion,
            String tokenHash,
            Instant createdAt) {
        this.id = id;
        this.ownerId = ownerId;
        this.hardwareSerial = hardwareSerial;
        this.firmwareVersion = firmwareVersion;
        this.tokenHash = tokenHash;
        this.status = DeviceStatus.ACTIVE;
        this.createdAt = createdAt;
    }

    public void revoke(Instant now) {
        this.status = DeviceStatus.REVOKED;
        this.revokedAt = now;
    }

    public boolean isRevoked() {
        return this.status == DeviceStatus.REVOKED;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOwnerId() {
        return ownerId;
    }

    public String getHardwareSerial() {
        return hardwareSerial;
    }

    public String getFirmwareVersion() {
        return firmwareVersion;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public DeviceStatus getStatus() {
        return status;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
