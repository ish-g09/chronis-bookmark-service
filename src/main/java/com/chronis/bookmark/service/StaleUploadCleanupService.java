package com.chronis.bookmark.service;

import com.chronis.bookmark.config.ChronisProperties;
import com.chronis.bookmark.domain.UploadSessionEntity;
import com.chronis.bookmark.domain.UploadStatus;
import com.chronis.bookmark.repository.UploadSessionRepository;
import com.chronis.bookmark.storage.BlobStorage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StaleUploadCleanupService {

    private static final List<UploadStatus> INCOMPLETE_STATES =
            List.of(UploadStatus.INITIATED, UploadStatus.UPLOADING);

    private final UploadSessionRepository uploadSessionRepository;
    private final BlobStorage blobStorage;
    private final AuditService auditService;
    private final ChronisProperties properties;
    private final Clock clock;

    public StaleUploadCleanupService(
            UploadSessionRepository uploadSessionRepository,
            BlobStorage blobStorage,
            AuditService auditService,
            ChronisProperties properties,
            Clock clock) {
        this.uploadSessionRepository = uploadSessionRepository;
        this.blobStorage = blobStorage;
        this.auditService = auditService;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${chronis.upload.cleanup-interval-ms:3600000}")
    @Transactional
    public void scheduledSweep() {
        Instant cutoff = clock.instant().minus(Duration.ofHours(properties.upload().staleTtlHours()));
        expireAbandonedSessions(cutoff);
    }

    @Transactional
    public int expireAbandonedSessions(Instant cutoff) {
        List<UploadSessionEntity> stale =
                uploadSessionRepository.findAllByStatusInAndUpdatedAtBefore(INCOMPLETE_STATES, cutoff);
        Instant now = clock.instant();
        for (UploadSessionEntity session : stale) {
            blobStorage.deleteIfExists(session.getStorageKey());
            session.markFailed(now);
            uploadSessionRepository.save(session);
            auditService.record(
                    "stale-reaper",
                    session.getDeviceId(),
                    session.getOwnerId(),
                    session.getClientEventId(),
                    "UPLOAD_EXPIRED",
                    "CLEANED",
                    "Removed abandoned partial uploadId=" + session.getId());
        }
        return stale.size();
    }
}
