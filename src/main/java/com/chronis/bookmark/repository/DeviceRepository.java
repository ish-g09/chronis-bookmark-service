package com.chronis.bookmark.repository;

import com.chronis.bookmark.domain.DeviceEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DeviceRepository extends JpaRepository<DeviceEntity, UUID> {
    Optional<DeviceEntity> findByIdAndOwnerId(UUID id, UUID ownerId);
    List<DeviceEntity> findAllByOwnerIdOrderByCreatedAtDesc(UUID ownerId);
}
