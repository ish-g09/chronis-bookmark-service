package com.chronis.bookmark.api;

import com.chronis.bookmark.api.dto.UploadDtos.BookmarkResponse;
import com.chronis.bookmark.domain.UserEntity;
import com.chronis.bookmark.security.AuthService;
import com.chronis.bookmark.service.ShareAndTwinService;
import com.chronis.bookmark.service.ShareAndTwinService.CreateShareRequest;
import com.chronis.bookmark.service.ShareAndTwinService.ShareLinkResponse;
import com.chronis.bookmark.service.ShareAndTwinService.SharedMemoryView;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class ShareAndTwinController {

    private final ShareAndTwinService shareAndTwinService;
    private final AuthService authService;

    public ShareAndTwinController(ShareAndTwinService shareAndTwinService, AuthService authService) {
        this.shareAndTwinService = shareAndTwinService;
        this.authService = authService;
    }

    @PostMapping("/bookmarks/{bookmarkId}/shares")
    public ResponseEntity<ShareLinkResponse> createShareLink(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader,
            @PathVariable UUID bookmarkId,
            @RequestBody(required = false) CreateShareRequest body,
            HttpServletRequest req) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        int ttl = (body == null || body.ttlMinutes() == null) ? 60 : body.ttlMinutes();
        ShareLinkResponse created = shareAndTwinService.createShareLink(
                owner, bookmarkId, ttl, TraceIdFilter.resolve(req));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @DeleteMapping("/shares/{shareId}")
    public ResponseEntity<Void> revokeShareLink(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader,
            @PathVariable UUID shareId,
            HttpServletRequest req) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        shareAndTwinService.revokeShareLink(owner, shareId, TraceIdFilter.resolve(req));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/shared/{shareToken}")
    public SharedMemoryView readSharedBookmark(@PathVariable String shareToken) {
        return shareAndTwinService.resolveSharedBookmark(shareToken);
    }

    @GetMapping("/twin/context")
    public List<BookmarkResponse> getDigitalTwinContext(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerHeader) {
        UserEntity owner = authService.authenticateUser(bearerHeader);
        return shareAndTwinService.getDigitalTwinContext(owner);
    }
}
