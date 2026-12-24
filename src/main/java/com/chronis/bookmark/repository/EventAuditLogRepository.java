package com.chronis.bookmark.repository;

import com.chronis.bookmark.domain.EventAuditLogEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EventAuditLogRepository extends JpaRepository<EventAuditLogEntity, UUID> {
    List<EventAuditLogEntity> findAllByDeviceIdAndClientEventIdOrderByCreatedAtAsc(
            UUID deviceId, UUID clientEventId);
    List<EventAuditLogEntity> findAllByTraceIdOrderByCreatedAtAsc(String traceId);
}
