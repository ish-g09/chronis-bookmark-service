package com.chronis.bookmark.repository;

import com.chronis.bookmark.domain.UploadSessionEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UploadSessionRepository extends JpaRepository<UploadSessionEntity, UUID> {

    Optional<UploadSessionEntity> findByDeviceIdAndClientEventId(UUID deviceId, UUID clientEventId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM UploadSessionEntity u WHERE u.id = :id AND u.deviceId = :deviceId")
    Optional<UploadSessionEntity> findByIdAndDeviceIdForUpdate(
            @Param("id") UUID id,
            @Param("deviceId") UUID deviceId);
}
