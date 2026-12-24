package com.chronis.bookmark.repository;

import com.chronis.bookmark.domain.UserEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {
    Optional<UserEntity> findByApiTokenHash(String apiTokenHash);
    Optional<UserEntity> findByEmail(String email);
}
