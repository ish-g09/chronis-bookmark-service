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
@Table(name = "upload_sessions")
public class UploadSessionEntity {

    @Id
    private UUID id;

    @Column(name = "device_id", nullable = false)
    private UUID deviceId;

    @Column(name = "owner_id", nullable = false)
    private UUID ownerId;

    @Column(name = "client_event_id", nullable = false)
    private UUID clientEventId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UploadStatus status;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(name = "transcript_summary")
    private String transcriptSummary;

    @Column(name = "content_type", nullable = false, length = 100)
    private String contentType;

    @Column(name = "expected_bytes", nullable = false)
    private long expectedBytes;

    @Column(name = "bytes_received", nullable = false)
    private long bytesReceived;

    @Column(name = "expected_sha256", nullable = false, length = 64)
    private String expectedSha256;

    @Column(name = "storage_key", nullable = false, unique = true)
    private String storageKey;

    @Column(name = "duration_ms", nullable = false)
    private int durationMs;

    @Column(name = "captured_at", nullable = false)
    private Instant capturedAt;

    @Column(name = "battery_percent")
    private Short batteryPercent;

    @Column(name = "firmware_version", length = 50)
    private String firmwareVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected UploadSessionEntity() {
    }

    public UploadSessionEntity(
            UUID id,
            UUID deviceId,
            UUID ownerId,
            UUID clientEventId,
            String title,
            String transcriptSummary,
            String contentType,
            long expectedBytes,
            String expectedSha256,
            String storageKey,
            int durationMs,
            Instant capturedAt,
            Short batteryPercent,
            String firmwareVersion,
            Instant now) {
        this.id = id;
        this.deviceId = deviceId;
        this.ownerId = ownerId;
        this.clientEventId = clientEventId;
        this.status = UploadStatus.INITIATED;
        this.title = title;
        this.transcriptSummary = transcriptSummary;
        this.contentType = contentType;
        this.expectedBytes = expectedBytes;
        this.bytesReceived = 0L;
        this.expectedSha256 = expectedSha256;
        this.storageKey = storageKey;
        this.durationMs = durationMs;
        this.capturedAt = capturedAt;
        this.batteryPercent = batteryPercent;
        this.firmwareVersion = firmwareVersion;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void recordBytesReceived(long newBytesReceived, Instant now) {
        this.bytesReceived = newBytesReceived;
        if (this.status == UploadStatus.INITIATED) {
            this.status = UploadStatus.UPLOADING;
        }
        this.updatedAt = now;
    }

    public void markCompleted(Instant now) {
        this.status = UploadStatus.COMPLETED;
        this.updatedAt = now;
    }

    public void markFailed(Instant now) {
        this.status = UploadStatus.FAILED;
        this.bytesReceived = 0L;
        this.updatedAt = now;
    }

    public void reopenAfterFailure(Instant now) {
        if (this.status == UploadStatus.FAILED) {
            this.status = UploadStatus.INITIATED;
            this.bytesReceived = 0L;
            this.updatedAt = now;
        }
    }

    public UUID getId() {
        return id;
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

    public UploadStatus getStatus() {
        return status;
    }

    public String getTitle() {
        return title;
    }

    public String getTranscriptSummary() {
        return transcriptSummary;
    }

    public String getContentType() {
        return contentType;
    }

    public long getExpectedBytes() {
        return expectedBytes;
    }

    public long getBytesReceived() {
        return bytesReceived;
    }

    public String getExpectedSha256() {
        return expectedSha256;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public int getDurationMs() {
        return durationMs;
    }

    public Instant getCapturedAt() {
        return capturedAt;
    }

    public Short getBatteryPercent() {
        return batteryPercent;
    }

    public String getFirmwareVersion() {
        return firmwareVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
