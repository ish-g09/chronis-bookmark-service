package com.chronis.bookmark.service;

import com.chronis.bookmark.api.dto.UploadDtos.AuditEventResponse;
import com.chronis.bookmark.api.dto.UploadDtos.BookmarkResponse;
import com.chronis.bookmark.domain.BookmarkEntity;
import com.chronis.bookmark.domain.BookmarkVisibility;
import com.chronis.bookmark.domain.UserEntity;
import com.chronis.bookmark.exception.ApiException;
import com.chronis.bookmark.repository.BookmarkRepository;
import com.chronis.bookmark.repository.EventAuditLogRepository;
import com.chronis.bookmark.storage.BlobStorage;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BookmarkService {

    private final BookmarkRepository bookmarkRepository;
    private final EventAuditLogRepository auditLogRepository;
    private final BlobStorage blobStorage;
    private final AuditService auditService;

    public BookmarkService(
            BookmarkRepository bookmarkRepository,
            EventAuditLogRepository auditLogRepository,
            BlobStorage blobStorage,
            AuditService auditService) {
        this.bookmarkRepository = bookmarkRepository;
        this.auditLogRepository = auditLogRepository;
        this.blobStorage = blobStorage;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<BookmarkResponse> listBookmarks(UserEntity owner) {
        return bookmarkRepository.findAllByOwnerIdOrderByCapturedAtDesc(owner.getId())
                .stream()
                .map(b -> UploadService.toResponse(b, false))
                .toList();
    }

    @Transactional(readOnly = true)
    public BookmarkResponse getBookmark(UserEntity owner, UUID bookmarkId, String traceId) {
        BookmarkEntity bookmark = loadOwnedBookmark(owner, bookmarkId, traceId);
        return UploadService.toResponse(bookmark, false);
    }

    @Transactional(readOnly = true)
    public byte[] getBookmarkPayload(UserEntity owner, UUID bookmarkId, String traceId) {
        BookmarkEntity bookmark = loadOwnedBookmark(owner, bookmarkId, traceId);
        return blobStorage.readAll(bookmark.getAudioStorageKey());
    }

    @Transactional
    public BookmarkResponse updateVisibility(
            UserEntity owner,
            UUID bookmarkId,
            BookmarkVisibility visibility,
            String traceId) {
        BookmarkEntity bookmark = loadOwnedBookmark(owner, bookmarkId, traceId);
        bookmark.setVisibility(visibility);
        bookmarkRepository.save(bookmark);
        auditService.record(
                traceId,
                bookmark.getDeviceId(),
                owner.getId(),
                bookmark.getClientEventId(),
                "BOOKMARK_VISIBILITY_UPDATED",
                "SUCCESS",
                "visibility=" + visibility);
        return UploadService.toResponse(bookmark, false);
    }

    @Transactional(readOnly = true)
    public List<AuditEventResponse> getBookmarkAuditTrail(UserEntity owner, UUID bookmarkId, String traceId) {
        BookmarkEntity bookmark = loadOwnedBookmark(owner, bookmarkId, traceId);
        return auditLogRepository
                .findAllByDeviceIdAndClientEventIdOrderByCreatedAtAsc(
                        bookmark.getDeviceId(), bookmark.getClientEventId())
                .stream()
                .map(e -> new AuditEventResponse(
                        e.getId(),
                        e.getTraceId(),
                        e.getDeviceId(),
                        e.getClientEventId(),
                        e.getEventType(),
                        e.getOutcome(),
                        e.getDetails(),
                        e.getCreatedAt()))
                .toList();
    }

    private BookmarkEntity loadOwnedBookmark(UserEntity owner, UUID bookmarkId, String traceId) {
        BookmarkEntity bookmark = bookmarkRepository.findById(bookmarkId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "BOOKMARK_NOT_FOUND",
                        "Bookmark not found"));

        if (!bookmark.getOwnerId().equals(owner.getId())) {
            auditService.record(
                    traceId,
                    bookmark.getDeviceId(),
                    owner.getId(),
                    bookmark.getClientEventId(),
                    "BOOKMARK_ACCESS",
                    "FORBIDDEN",
                    "Cross-account read blocked for bookmarkId=" + bookmarkId);
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "BOOKMARK_ACCESS_DENIED",
                    "You do not have permission to access this bookmark");
        }
        return bookmark;
    }
}
