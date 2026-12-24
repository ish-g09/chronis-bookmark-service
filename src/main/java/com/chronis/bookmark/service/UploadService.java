package com.chronis.bookmark.service;

import com.chronis.bookmark.api.dto.UploadDtos.BookmarkResponse;
import com.chronis.bookmark.api.dto.UploadDtos.InitUploadRequest;
import com.chronis.bookmark.api.dto.UploadDtos.UploadSessionResponse;
import com.chronis.bookmark.config.ChronisProperties;
import com.chronis.bookmark.domain.BookmarkEntity;
import com.chronis.bookmark.domain.DeviceEntity;
import com.chronis.bookmark.domain.UploadSessionEntity;
import com.chronis.bookmark.domain.UploadStatus;
import com.chronis.bookmark.exception.ApiException;
import com.chronis.bookmark.repository.BookmarkRepository;
import com.chronis.bookmark.repository.UploadSessionRepository;
import com.chronis.bookmark.security.TokenHasher;
import com.chronis.bookmark.storage.BlobStorage;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class UploadService {

    private static final HttpStatus UNPROCESSABLE_ENTITY = HttpStatus.valueOf(422);

    private final UploadSessionRepository uploadSessionRepository;
    private final BookmarkRepository bookmarkRepository;
    private final BlobStorage blobStorage;
    private final AuditService auditService;
    private final ChronisProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public UploadService(
            UploadSessionRepository uploadSessionRepository,
            BookmarkRepository bookmarkRepository,
            BlobStorage blobStorage,
            AuditService auditService,
            ChronisProperties properties,
            TransactionTemplate transactionTemplate,
            Clock clock) {
        this.uploadSessionRepository = uploadSessionRepository;
        this.bookmarkRepository = bookmarkRepository;
        this.blobStorage = blobStorage;
        this.auditService = auditService;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public UploadSessionResponse initOrResumeUpload(
            DeviceEntity device,
            InitUploadRequest request,
            String traceId) {
        long maxPayload = properties.upload().maxPayloadBytes();
        if (request.expectedBytes() > maxPayload) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "PAYLOAD_TOO_LARGE",
                    "Payload exceeds maximum allowed size",
                    Map.of("maxPayloadBytes", maxPayload, "expectedBytes", request.expectedBytes()));
        }

        try {
            return transactionTemplate.execute(status -> createOrResumeInTx(device, request, traceId));
        } catch (DataIntegrityViolationException race) {
            // Concurrent init for the exact same (device_id, client_event_id): safely load existing session
            return transactionTemplate.execute(status -> resumeExistingOrFail(device, request, traceId));
        }
    }

    private UploadSessionResponse createOrResumeInTx(
            DeviceEntity device,
            InitUploadRequest request,
            String traceId) {
        Optional<UploadSessionEntity> existingOpt = uploadSessionRepository
                .findByDeviceIdAndClientEventId(device.getId(), request.clientEventId());

        if (existingOpt.isPresent()) {
            return verifyAndBuildResumeResponse(device, existingOpt.get(), request, traceId);
        }

        Instant now = clock.instant();
        String storageKey = device.getOwnerId() + "/" + device.getId() + "/" + request.clientEventId() + ".bin";
        String contentType = (request.contentType() == null || request.contentType().isBlank())
                ? "audio/ogg"
                : request.contentType().trim();
        String firmware = (request.firmwareVersion() == null || request.firmwareVersion().isBlank())
                ? device.getFirmwareVersion()
                : request.firmwareVersion().trim();

        UploadSessionEntity created = new UploadSessionEntity(
                UUID.randomUUID(),
                device.getId(),
                device.getOwnerId(),
                request.clientEventId(),
                request.title().trim(),
                request.transcriptSummary(),
                contentType,
                request.expectedBytes(),
                request.expectedSha256().toLowerCase(),
                storageKey,
                request.durationMs(),
                request.capturedAt(),
                request.batteryPercent(),
                firmware,
                now);
        uploadSessionRepository.saveAndFlush(created);

        auditService.record(
                traceId,
                device.getId(),
                device.getOwnerId(),
                request.clientEventId(),
                "UPLOAD_INITIATED",
                "SUCCESS",
                "uploadId=" + created.getId() + ", expectedBytes=" + created.getExpectedBytes());

        return new UploadSessionResponse(
                created.getId(),
                created.getDeviceId(),
                created.getClientEventId(),
                created.getStatus(),
                created.getExpectedBytes(),
                created.getBytesReceived(),
                false,
                null,
                created.getUpdatedAt());
    }

    private UploadSessionResponse resumeExistingOrFail(
            DeviceEntity device,
            InitUploadRequest request,
            String traceId) {
        UploadSessionEntity existing = uploadSessionRepository
                .findByDeviceIdAndClientEventId(device.getId(), request.clientEventId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.CONFLICT,
                        "UPLOAD_INIT_CONFLICT",
                        "Concurrent upload initialization conflict; please retry"));
        return verifyAndBuildResumeResponse(device, existing, request, traceId);
    }

    private UploadSessionResponse verifyAndBuildResumeResponse(
            DeviceEntity device,
            UploadSessionEntity existing,
            InitUploadRequest request,
            String traceId) {
        boolean sameHash = existing.getExpectedSha256().equalsIgnoreCase(request.expectedSha256());
        boolean sameSize = existing.getExpectedBytes() == request.expectedBytes();
        if (!sameHash || !sameSize) {
            auditService.record(
                    traceId,
                    device.getId(),
                    device.getOwnerId(),
                    request.clientEventId(),
                    "UPLOAD_INIT_CONFLICT",
                    "REJECTED",
                    "clientEventId reused with different payload digest or size");
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "IDEMPOTENCY_CONFLICT",
                    "clientEventId was already used with a different payload size or SHA-256 checksum",
                    Map.of(
                            "clientEventId", request.clientEventId().toString(),
                            "existingExpectedBytes", existing.getExpectedBytes()));
        }

        UUID bookmarkId = null;
        if (existing.getStatus() == UploadStatus.COMPLETED) {
            bookmarkId = bookmarkRepository
                    .findByDeviceIdAndClientEventId(device.getId(), existing.getClientEventId())
                    .map(BookmarkEntity::getId)
                    .orElse(null);
        } else if (existing.getStatus() == UploadStatus.FAILED) {
            existing.reopenAfterFailure(clock.instant());
            uploadSessionRepository.save(existing);
        }

        auditService.record(
                traceId,
                device.getId(),
                device.getOwnerId(),
                existing.getClientEventId(),
                "UPLOAD_RESUMED",
                "SUCCESS",
                "uploadId=" + existing.getId() + ", bytesReceived=" + existing.getBytesReceived()
                        + ", status=" + existing.getStatus());

        return new UploadSessionResponse(
                existing.getId(),
                existing.getDeviceId(),
                existing.getClientEventId(),
                existing.getStatus(),
                existing.getExpectedBytes(),
                existing.getBytesReceived(),
                true,
                bookmarkId,
                existing.getUpdatedAt());
    }

    @Transactional
    public UploadSessionResponse uploadChunk(
            DeviceEntity device,
            UUID uploadId,
            long offset,
            byte[] chunkBytes,
            String expectedChunkSha256,
            String traceId) {
        if (chunkBytes == null || chunkBytes.length == 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "EMPTY_CHUNK",
                    "Upload chunk body must not be empty");
        }
        if (offset < 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_CHUNK_OFFSET",
                    "Chunk offset must be non-negative");
        }
        if (expectedChunkSha256 != null && !expectedChunkSha256.isBlank()) {
            String trimmedSha = expectedChunkSha256.trim();
            String actualChunkSha = TokenHasher.sha256Hex(chunkBytes);
            if (!actualChunkSha.equalsIgnoreCase(trimmedSha)) {
                auditService.record(
                        traceId,
                        device.getId(),
                        device.getOwnerId(),
                        null,
                        "CHUNK_CHECKSUM_MISMATCH",
                        "REJECTED",
                        "offset=" + offset + ", expected=" + trimmedSha + ", actual=" + actualChunkSha);
                throw new ApiException(
                        UNPROCESSABLE_ENTITY,
                        "CHUNK_CHECKSUM_MISMATCH",
                        "Chunk payload did not match X-Chunk-Sha256 digest",
                        Map.of("expectedChunkSha256", trimmedSha, "actualChunkSha256", actualChunkSha));
            }
        }

        UploadSessionEntity session = uploadSessionRepository
                .findByIdAndDeviceIdForUpdate(uploadId, device.getId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "UPLOAD_NOT_FOUND",
                        "Upload session not found for this device"));

        if (session.getStatus() == UploadStatus.COMPLETED) {
            UUID bookmarkId = bookmarkRepository
                    .findByDeviceIdAndClientEventId(device.getId(), session.getClientEventId())
                    .map(BookmarkEntity::getId)
                    .orElse(null);
            return new UploadSessionResponse(
                    session.getId(),
                    session.getDeviceId(),
                    session.getClientEventId(),
                    session.getStatus(),
                    session.getExpectedBytes(),
                    session.getBytesReceived(),
                    true,
                    bookmarkId,
                    session.getUpdatedAt());
        }

        if (offset + chunkBytes.length > session.getExpectedBytes()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "CHUNK_EXCEEDS_EXPECTED_SIZE",
                    "Chunk exceeds declared expectedBytes",
                    Map.of(
                            "offset", offset,
                            "chunkLength", chunkBytes.length,
                            "expectedBytes", session.getExpectedBytes()));
        }

        long storedSize = blobStorage.writeChunk(session.getStorageKey(), offset, chunkBytes);
        session.recordBytesReceived(storedSize, clock.instant());
        uploadSessionRepository.save(session);

        auditService.record(
                traceId,
                device.getId(),
                device.getOwnerId(),
                session.getClientEventId(),
                "CHUNK_RECEIVED",
                "SUCCESS",
                "offset=" + offset + ", chunkBytes=" + chunkBytes.length + ", bytesReceived=" + storedSize);

        return new UploadSessionResponse(
                session.getId(),
                session.getDeviceId(),
                session.getClientEventId(),
                session.getStatus(),
                session.getExpectedBytes(),
                session.getBytesReceived(),
                false,
                null,
                session.getUpdatedAt());
    }

    @Transactional
    public BookmarkResponse finalizeUpload(DeviceEntity device, UUID uploadId, String traceId) {
        UploadSessionEntity session = uploadSessionRepository
                .findByIdAndDeviceIdForUpdate(uploadId, device.getId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "UPLOAD_NOT_FOUND",
                        "Upload session not found for this device"));

        if (session.getStatus() == UploadStatus.COMPLETED) {
            BookmarkEntity existing = bookmarkRepository
                    .findByDeviceIdAndClientEventId(device.getId(), session.getClientEventId())
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.INTERNAL_SERVER_ERROR,
                            "BOOKMARK_STATE_INCONSISTENT",
                            "Upload completed but bookmark record was not found"));
            auditService.record(
                    traceId,
                    device.getId(),
                    device.getOwnerId(),
                    session.getClientEventId(),
                    "UPLOAD_FINALIZE_RETRY",
                    "DEDUPLICATED",
                    "Returned existing bookmarkId=" + existing.getId());
            return toResponse(existing, true);
        }

        long actualBytes = blobStorage.currentSize(session.getStorageKey());
        if (actualBytes != session.getExpectedBytes()) {
            auditService.record(
                    traceId,
                    device.getId(),
                    device.getOwnerId(),
                    session.getClientEventId(),
                    "UPLOAD_FINALIZE",
                    "INCOMPLETE",
                    "bytesReceived=" + actualBytes + ", expectedBytes=" + session.getExpectedBytes());
            throw new ApiException(
                    UNPROCESSABLE_ENTITY,
                    "INCOMPLETE_UPLOAD",
                    "Cannot finalize upload before all bytes are received; resume from bytesReceived",
                    Map.of(
                            "bytesReceived", actualBytes,
                            "expectedBytes", session.getExpectedBytes()));
        }

        String actualSha256 = blobStorage.sha256Hex(session.getStorageKey());
        if (!actualSha256.equalsIgnoreCase(session.getExpectedSha256())) {
            auditService.record(
                    traceId,
                    device.getId(),
                    device.getOwnerId(),
                    session.getClientEventId(),
                    "UPLOAD_FINALIZE",
                    "CHECKSUM_MISMATCH",
                    "expected=" + session.getExpectedSha256() + ", actual=" + actualSha256);
            throw new ApiException(
                    UNPROCESSABLE_ENTITY,
                    "CHECKSUM_MISMATCH",
                    "Stored upload payload failed SHA-256 integrity verification",
                    Map.of(
                            "expectedSha256", session.getExpectedSha256(),
                            "actualSha256", actualSha256));
        }

        Instant now = clock.instant();
        BookmarkEntity bookmark = new BookmarkEntity(
                UUID.randomUUID(),
                session.getOwnerId(),
                session.getDeviceId(),
                session.getId(),
                session.getClientEventId(),
                session.getTitle(),
                session.getTranscriptSummary(),
                session.getStorageKey(),
                actualSha256,
                actualBytes,
                session.getDurationMs(),
                session.getCapturedAt(),
                now);
        bookmarkRepository.saveAndFlush(bookmark);

        session.markCompleted(now);
        uploadSessionRepository.save(session);

        auditService.record(
                traceId,
                device.getId(),
                device.getOwnerId(),
                session.getClientEventId(),
                "BOOKMARK_CREATED",
                "SUCCESS",
                "bookmarkId=" + bookmark.getId());

        return toResponse(bookmark, false);
    }

    public static BookmarkResponse toResponse(BookmarkEntity entity, boolean deduplicated) {
        return new BookmarkResponse(
                entity.getId(),
                entity.getOwnerId(),
                entity.getDeviceId(),
                entity.getUploadSessionId(),
                entity.getClientEventId(),
                entity.getTitle(),
                entity.getTranscriptSummary(),
                entity.getAudioSha256(),
                entity.getAudioSizeBytes(),
                entity.getDurationMs(),
                entity.getCapturedAt(),
                entity.getVisibility(),
                entity.getCreatedAt(),
                deduplicated);
    }
}
