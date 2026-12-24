package com.chronis.bookmark.service;

import com.chronis.bookmark.domain.EventAuditLogEntity;
import com.chronis.bookmark.repository.EventAuditLogRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditService {

    private final EventAuditLogRepository auditLogRepository;
    private final Clock clock;

    public AuditService(EventAuditLogRepository auditLogRepository, Clock clock) {
        this.auditLogRepository = auditLogRepository;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(
            String traceId,
            UUID deviceId,
            UUID ownerId,
            UUID clientEventId,
            String eventType,
            String outcome,
            String details) {
        EventAuditLogEntity entry = new EventAuditLogEntity(
                UUID.randomUUID(),
                traceId == null || traceId.isBlank() ? UUID.randomUUID().toString() : traceId,
                deviceId,
                ownerId,
                clientEventId,
                eventType,
                outcome,
                details,
                clock.instant());
        auditLogRepository.save(entry);
    }
}
