package com.chronis.bookmark.api.dto;

import com.chronis.bookmark.domain.BookmarkVisibility;
import com.chronis.bookmark.domain.UploadStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class UploadDtos {

    private UploadDtos() {
    }

    public record InitUploadRequest(
            @NotNull UUID clientEventId,
            @NotBlank @Size(max = 200) String title,
            @Size(max = 4000) String transcriptSummary,
            @Size(max = 100) String contentType,
            @Positive long expectedBytes,
            @NotBlank @Pattern(regexp = "^[a-fA-F0-9]{64}$", message = "expectedSha256 must be a 64-char hex SHA-256")
            String expectedSha256,
            @Positive int durationMs,
            @NotNull Instant capturedAt,
            @Min(0) @Max(100) Short batteryPercent,
            @Size(max = 50) String firmwareVersion) {
    }

    public record UploadSessionResponse(
            UUID uploadId,
            UUID deviceId,
            UUID clientEventId,
            UploadStatus status,
            long expectedBytes,
            long bytesReceived,
            boolean resumed,
            UUID bookmarkId,
            Instant updatedAt) {
    }

    public record BookmarkResponse(
            UUID id,
            UUID ownerId,
            UUID deviceId,
            UUID uploadSessionId,
            UUID clientEventId,
            String title,
            String transcriptSummary,
            String audioSha256,
            long audioSizeBytes,
            int durationMs,
            Instant capturedAt,
            BookmarkVisibility visibility,
            Instant createdAt,
            boolean deduplicated) {
    }

    public record UpdateVisibilityRequest(
            @NotNull BookmarkVisibility visibility) {
    }

    public record AuditEventResponse(
            UUID id,
            String traceId,
            UUID deviceId,
            UUID clientEventId,
            String eventType,
            String outcome,
            String details,
            Instant createdAt) {
    }
}
