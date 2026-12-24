package com.chronis.bookmark.repository;

import com.chronis.bookmark.domain.BookmarkEntity;
import com.chronis.bookmark.domain.BookmarkVisibility;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BookmarkRepository extends JpaRepository<BookmarkEntity, UUID> {
    Optional<BookmarkEntity> findByDeviceIdAndClientEventId(UUID deviceId, UUID clientEventId);
    List<BookmarkEntity> findAllByOwnerIdOrderByCapturedAtDesc(UUID ownerId);
    List<BookmarkEntity> findAllByOwnerIdAndVisibilityOrderByCapturedAtDesc(
            UUID ownerId, BookmarkVisibility visibility);
    Optional<BookmarkEntity> findByIdAndOwnerId(UUID id, UUID ownerId);
    long countByDeviceIdAndClientEventId(UUID deviceId, UUID clientEventId);
}
