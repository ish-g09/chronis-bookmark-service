package com.chronis.bookmark.service;

import com.chronis.bookmark.api.dto.UploadDtos.BookmarkResponse;
import com.chronis.bookmark.domain.BookmarkEntity;
import com.chronis.bookmark.domain.BookmarkShareEntity;
import com.chronis.bookmark.domain.BookmarkVisibility;
import com.chronis.bookmark.domain.UserEntity;
import com.chronis.bookmark.exception.ApiException;
import com.chronis.bookmark.repository.BookmarkRepository;
import com.chronis.bookmark.repository.BookmarkShareRepository;
import com.chronis.bookmark.security.TokenHasher;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ShareAndTwinService {

    private final BookmarkRepository bookmarkRepository;
    private final BookmarkShareRepository shareRepository;
    private final AuditService auditService;
    private final Clock clock;

    public ShareAndTwinService(
            BookmarkRepository bookmarkRepository,
            BookmarkShareRepository shareRepository,
            AuditService auditService,
            Clock clock) {
        this.bookmarkRepository = bookmarkRepository;
        this.shareRepository = shareRepository;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public ShareLinkResponse createShareLink(
            UserEntity owner,
            UUID bookmarkId,
            int ttlMinutes,
            String traceId) {
        BookmarkEntity bookmark = bookmarkRepository.findById(bookmarkId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "BOOKMARK_NOT_FOUND", "Bookmark not found"));
        if (!bookmark.getOwnerId().equals(owner.getId())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "BOOKMARK_ACCESS_DENIED", "You do not own this bookmark");
        }

        int safeTtl = Math.max(1, Math.min(ttlMinutes, 10_080)); // 1 min .. 7 days
        Instant now = clock.instant();
        Instant expiresAt = now.plus(Duration.ofMinutes(safeTtl));
        String rawToken = TokenHasher.generateOpaqueToken("shr");

        BookmarkShareEntity share = new BookmarkShareEntity(
                UUID.randomUUID(),
                bookmark.getId(),
                owner.getId(),
                TokenHasher.sha256Hex(rawToken),
                expiresAt,
                now);
        shareRepository.save(share);

        auditService.record(
                traceId,
                bookmark.getDeviceId(),
                owner.getId(),
                bookmark.getClientEventId(),
                "SHARE_LINK_CREATED",
                "SUCCESS",
                "shareId=" + share.getId() + ", expiresAt=" + expiresAt);

        return new ShareLinkResponse(share.getId(), bookmark.getId(), rawToken, expiresAt);
    }

    @Transactional
    public void revokeShareLink(UserEntity owner, UUID shareId, String traceId) {
        BookmarkShareEntity share = shareRepository.findById(shareId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "SHARE_NOT_FOUND", "Share link not found"));
        if (!share.getOwnerId().equals(owner.getId())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "SHARE_ACCESS_DENIED", "You do not own this share link");
        }
        if (share.getRevokedAt() == null) {
            share.revoke(clock.instant());
            shareRepository.save(share);
            auditService.record(
                    traceId, null, owner.getId(), null, "SHARE_LINK_REVOKED", "SUCCESS", "shareId=" + shareId);
        }
    }

    @Transactional(readOnly = true)
    public SharedMemoryView resolveSharedBookmark(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SHARE_NOT_FOUND", "Share token not found");
        }
        BookmarkShareEntity share = shareRepository.findByTokenHash(TokenHasher.sha256Hex(rawToken.trim()))
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "SHARE_NOT_FOUND", "Share link not found"));

        if (!share.isActiveAt(clock.instant())) {
            throw new ApiException(
                    HttpStatus.GONE,
                    "SHARE_REVOKED_OR_EXPIRED",
                    "This shared memory link has expired or been revoked by its owner");
        }

        BookmarkEntity bookmark = bookmarkRepository.findById(share.getBookmarkId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "BOOKMARK_NOT_FOUND", "Bookmark no longer exists"));

        return new SharedMemoryView(
                bookmark.getId(),
                bookmark.getTitle(),
                bookmark.getTranscriptSummary(),
                bookmark.getDurationMs(),
                bookmark.getCapturedAt(),
                share.getExpiresAt());
    }

    @Transactional(readOnly = true)
    public List<BookmarkResponse> getDigitalTwinContext(UserEntity owner) {
        return bookmarkRepository
                .findAllByOwnerIdAndVisibilityOrderByCapturedAtDesc(owner.getId(), BookmarkVisibility.SHARED)
                .stream()
                .map(b -> UploadService.toResponse(b, false))
                .toList();
    }

    public record CreateShareRequest(Integer ttlMinutes) {}

    public record ShareLinkResponse(
            UUID shareId,
            UUID bookmarkId,
            String shareToken,
            Instant expiresAt) {}

    public record SharedMemoryView(
            UUID bookmarkId,
            String title,
            String transcriptSummary,
            int durationMs,
            Instant capturedAt,
            Instant shareExpiresAt) {}
}
