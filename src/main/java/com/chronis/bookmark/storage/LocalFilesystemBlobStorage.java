package com.chronis.bookmark.storage;

import com.chronis.bookmark.config.ChronisProperties;
import com.chronis.bookmark.exception.ApiException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "chronis.storage.provider", havingValue = "local", matchIfMissing = true)
public class LocalFilesystemBlobStorage implements BlobStorage {

    private final Path baseDir;

    public LocalFilesystemBlobStorage(ChronisProperties properties) {
        this.baseDir = properties.storage().baseDir().toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.baseDir);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to initialize blob storage directory: " + this.baseDir, e);
        }
    }

    @Override
    public long writeChunk(String storageKey, long offset, byte[] data) {
        if (offset < 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_CHUNK_OFFSET",
                    "Chunk offset must be non-negative");
        }
        Path target = resolveSafe(storageKey);
        try {
            Files.createDirectories(target.getParent());
            long existingSize = Files.exists(target) ? Files.size(target) : 0L;
            if (offset > existingSize) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "INVALID_CHUNK_OFFSET",
                        "Chunk offset exceeds bytes currently stored; resume from bytesReceived",
                        Map.of("expectedMaxOffset", existingSize, "receivedOffset", offset));
            }
            try (RandomAccessFile raf = new RandomAccessFile(target.toFile(), "rw")) {
                raf.seek(offset);
                raf.write(data);
                return raf.length();
            }
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "STORAGE_WRITE_ERROR",
                    "Failed to persist upload chunk");
        }
    }

    @Override
    public long currentSize(String storageKey) {
        Path target = resolveSafe(storageKey);
        try {
            return Files.exists(target) ? Files.size(target) : 0L;
        } catch (IOException e) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "STORAGE_READ_ERROR",
                    "Failed to inspect stored upload size");
        }
    }

    @Override
    public String sha256Hex(String storageKey) {
        Path target = resolveSafe(storageKey);
        if (!Files.exists(target)) {
            return "";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(target);
                 DigestInputStream dis = new DigestInputStream(in, digest)) {
                byte[] buffer = new byte[8192];
                while (dis.read(buffer) != -1) {
                    // stream through digest
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "STORAGE_HASH_ERROR",
                    "Failed to compute SHA-256 checksum for stored upload");
        }
    }

    @Override
    public byte[] readAll(String storageKey) {
        Path target = resolveSafe(storageKey);
        try {
            if (!Files.exists(target)) {
                throw new ApiException(
                        HttpStatus.NOT_FOUND,
                        "BLOB_NOT_FOUND",
                        "Audio payload not found in storage");
            }
            return Files.readAllBytes(target);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "STORAGE_READ_ERROR",
                    "Failed to read stored payload");
        }
    }

    @Override
    public void deleteIfExists(String storageKey) {
        Path target = resolveSafe(storageKey);
        try {
            Files.deleteIfExists(target);
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }

    private Path resolveSafe(String storageKey) {
        Path resolved = baseDir.resolve(storageKey).normalize();
        if (!resolved.startsWith(baseDir)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_STORAGE_KEY",
                    "Invalid storage key path");
        }
        return resolved;
    }
}
