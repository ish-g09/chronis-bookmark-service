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
@Table(name = "bookmarks")
public class BookmarkEntity {

    @Id
    private UUID id;

    @Column(name = "owner_id", nullable = false)
    private UUID ownerId;

    @Column(name = "device_id", nullable = false)
    private UUID deviceId;

    @Column(name = "upload_session_id", nullable = false, unique = true)
    private UUID uploadSessionId;

    @Column(name = "client_event_id", nullable = false)
    private UUID clientEventId;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(name = "transcript_summary")
    private String transcriptSummary;

    @Column(name = "audio_storage_key", nullable = false)
    private String audioStorageKey;

    @Column(name = "audio_sha256", nullable = false, length = 64)
    private String audioSha256;

    @Column(name = "audio_size_bytes", nullable = false)
    private long audioSizeBytes;

    @Column(name = "duration_ms", nullable = false)
    private int durationMs;

    @Column(name = "captured_at", nullable = false)
    private Instant capturedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BookmarkVisibility visibility;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected BookmarkEntity() {
    }

    public BookmarkEntity(
            UUID id,
            UUID ownerId,
            UUID deviceId,
            UUID uploadSessionId,
            UUID clientEventId,
            String title,
            String transcriptSummary,
            String audioStorageKey,
            String audioSha256,
            long audioSizeBytes,
            int durationMs,
            Instant capturedAt,
            Instant createdAt) {
        this.id = id;
        this.ownerId = ownerId;
        this.deviceId = deviceId;
        this.uploadSessionId = uploadSessionId;
        this.clientEventId = clientEventId;
        this.title = title;
        this.transcriptSummary = transcriptSummary;
        this.audioStorageKey = audioStorageKey;
        this.audioSha256 = audioSha256;
        this.audioSizeBytes = audioSizeBytes;
        this.durationMs = durationMs;
        this.capturedAt = capturedAt;
        this.visibility = BookmarkVisibility.PRIVATE;
        this.createdAt = createdAt;
    }

    public void setVisibility(BookmarkVisibility visibility) {
        this.visibility = visibility;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOwnerId() {
        return ownerId;
    }

    public UUID getDeviceId() {
        return deviceId;
    }

    public UUID getUploadSessionId() {
        return uploadSessionId;
    }

    public UUID getClientEventId() {
        return clientEventId;
    }

    public String getTitle() {
        return title;
    }

    public String getTranscriptSummary() {
        return transcriptSummary;
    }

    public String getAudioStorageKey() {
        return audioStorageKey;
    }

    public String getAudioSha256() {
        return audioSha256;
    }

    public long getAudioSizeBytes() {
        return audioSizeBytes;
    }

    public int getDurationMs() {
        return durationMs;
    }

    public Instant getCapturedAt() {
        return capturedAt;
    }

    public BookmarkVisibility getVisibility() {
        return visibility;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
