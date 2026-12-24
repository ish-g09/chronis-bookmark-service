package com.chronis.bookmark.api;

import com.chronis.bookmark.api.dto.UploadDtos.AuditEventResponse;
import com.chronis.bookmark.api.dto.UploadDtos.BookmarkResponse;
import com.chronis.bookmark.api.dto.UploadDtos.UpdateVisibilityRequest;
import com.chronis.bookmark.domain.UserEntity;
import com.chronis.bookmark.security.AuthService;
import com.chronis.bookmark.service.BookmarkService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/bookmarks")
public class OwnerBookmarkController {

    private final BookmarkService bookmarkService;
    private final AuthService authService;

    public OwnerBookmarkController(BookmarkService bookmarkService, AuthService authService) {
        this.bookmarkService = bookmarkService;
        this.authService = authService;
    }

    @GetMapping
    public List<BookmarkResponse> listBookmarks(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        return bookmarkService.listBookmarks(owner);
    }

    @GetMapping("/{bookmarkId}")
    public BookmarkResponse getBookmark(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader,
            @PathVariable UUID bookmarkId,
            HttpServletRequest req) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        return bookmarkService.getBookmark(owner, bookmarkId, TraceIdFilter.resolve(req));
    }

    @GetMapping(value = "/{bookmarkId}/audio", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<byte[]> downloadAudio(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader,
            @PathVariable UUID bookmarkId,
            HttpServletRequest req) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        byte[] bytes = bookmarkService.getBookmarkPayload(owner, bookmarkId, TraceIdFilter.resolve(req));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(bytes);
    }

    @PatchMapping("/{bookmarkId}/visibility")
    public BookmarkResponse updateVisibility(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader,
            @PathVariable UUID bookmarkId,
            @Valid @RequestBody UpdateVisibilityRequest payload,
            HttpServletRequest req) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        return bookmarkService.updateVisibility(
                owner, bookmarkId, payload.visibility(), TraceIdFilter.resolve(req));
    }

    @GetMapping("/{bookmarkId}/trace")
    public List<AuditEventResponse> getAuditTrail(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader,
            @PathVariable UUID bookmarkId,
            HttpServletRequest req) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        return bookmarkService.getBookmarkAuditTrail(owner, bookmarkId, TraceIdFilter.resolve(req));
    }
}
