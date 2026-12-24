package com.chronis.bookmark.api;

import com.chronis.bookmark.api.dto.UploadDtos.BookmarkResponse;
import com.chronis.bookmark.api.dto.UploadDtos.InitUploadRequest;
import com.chronis.bookmark.api.dto.UploadDtos.UploadSessionResponse;
import com.chronis.bookmark.domain.DeviceEntity;
import com.chronis.bookmark.security.AuthService;
import com.chronis.bookmark.service.UploadService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import com.chronis.bookmark.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/uploads")
public class PendantUploadController {

    public static final String HDR_DEVICE_ID = "X-Device-Id";
    public static final String HDR_DEVICE_TOKEN = "X-Device-Token";
    public static final String HDR_UPLOAD_OFFSET = "X-Upload-Offset";
    public static final String HDR_CHUNK_SHA256 = "X-Chunk-Sha256";

    private final UploadService uploadService;
    private final AuthService authService;

    public PendantUploadController(UploadService uploadService, AuthService authService) {
        this.uploadService = uploadService;
        this.authService = authService;
    }

    @PostMapping("/init")
    public ResponseEntity<UploadSessionResponse> initUpload(
            @RequestHeader(value = HDR_DEVICE_ID, required = false) String rawDeviceId,
            @RequestHeader(value = HDR_DEVICE_TOKEN, required = false) String rawDeviceToken,
            @Valid @RequestBody InitUploadRequest spec,
            HttpServletRequest req) {
        String trace = TraceIdFilter.resolve(req);
        DeviceEntity pendant = authService.authenticateDevice(rawDeviceId, rawDeviceToken, trace);
        UploadSessionResponse session = uploadService.initOrResumeUpload(pendant, spec, trace);
        HttpStatus code = session.resumed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(code).body(session);
    }

    @PutMapping("/{uploadId}/chunks")
    public UploadSessionResponse uploadChunk(
            @RequestHeader(value = HDR_DEVICE_ID, required = false) String rawDeviceId,
            @RequestHeader(value = HDR_DEVICE_TOKEN, required = false) String rawDeviceToken,
            @RequestHeader(value = HDR_UPLOAD_OFFSET, defaultValue = "0") long byteOffset,
            @RequestHeader(value = HDR_CHUNK_SHA256, required = false) String chunkSha256,
            @PathVariable UUID uploadId,
            HttpServletRequest req) {
        String trace = TraceIdFilter.resolve(req);
        DeviceEntity pendant = authService.authenticateDevice(rawDeviceId, rawDeviceToken, trace);
        byte[] audioSlice = readCompleteChunkBody(req);
        return uploadService.uploadChunk(pendant, uploadId, byteOffset, audioSlice, chunkSha256, trace);
    }

    private byte[] readCompleteChunkBody(HttpServletRequest req) {
        long declaredLength = req.getContentLengthLong();
        try {
            byte[] body = req.getInputStream().readAllBytes();
            if (declaredLength > 0 && body.length != declaredLength) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "TRUNCATED_CHUNK_STREAM",
                        "Chunk stream ended before declared Content-Length was received",
                        Map.of("declaredBytes", declaredLength, "receivedBytes", body.length));
            }
            return body;
        } catch (IOException ex) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "TRUNCATED_CHUNK_STREAM",
                    "Client connection dropped while streaming chunk payload");
        }
    }

    @PostMapping("/{uploadId}/finalize")
    public ResponseEntity<BookmarkResponse> finalizeUpload(
            @RequestHeader(value = HDR_DEVICE_ID, required = false) String rawDeviceId,
            @RequestHeader(value = HDR_DEVICE_TOKEN, required = false) String rawDeviceToken,
            @PathVariable UUID uploadId,
            HttpServletRequest req) {
        String trace = TraceIdFilter.resolve(req);
        DeviceEntity pendant = authService.authenticateDevice(rawDeviceId, rawDeviceToken, trace);
        BookmarkResponse sealed = uploadService.finalizeUpload(pendant, uploadId, trace);
        HttpStatus code = sealed.deduplicated() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(code).body(sealed);
    }
}
