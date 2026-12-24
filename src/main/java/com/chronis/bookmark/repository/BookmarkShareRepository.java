package com.chronis.bookmark.repository;

import com.chronis.bookmark.domain.BookmarkShareEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BookmarkShareRepository extends JpaRepository<BookmarkShareEntity, UUID> {
    Optional<BookmarkShareEntity> findByTokenHash(String tokenHash);
}
