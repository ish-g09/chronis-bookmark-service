package com.chronis.bookmark.storage;

import com.chronis.bookmark.config.ChronisProperties;
import com.chronis.bookmark.exception.ApiException;
import com.chronis.bookmark.security.TokenHasher;
import java.net.URI;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * S3-compatible object storage adapter (AWS S3 / MinIO / Cloudflare R2).
 * Enabled when {@code chronis.storage.provider=s3}.
 */
@Component
@ConditionalOnProperty(name = "chronis.storage.provider", havingValue = "s3")
public class S3BlobStorage implements BlobStorage {

    private final S3Client s3;
    private final String bucket;

    @Autowired
    public S3BlobStorage(ChronisProperties properties) {
        ChronisProperties.S3 cfg = properties.storage().s3();
        this.bucket = cfg.bucket();
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(cfg.region()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(cfg.accessKey(), cfg.secretKey())));
        if (cfg.endpoint() != null && !cfg.endpoint().isBlank()) {
            builder.endpointOverride(URI.create(cfg.endpoint())).forcePathStyle(true);
        }
        this.s3 = builder.build();
    }

    S3BlobStorage(S3Client s3, String bucket) {
        this.s3 = s3;
        this.bucket = bucket;
    }

    @Override
    public long writeChunk(String storageKey, long offset, byte[] data) {
        if (offset < 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "INVALID_CHUNK_OFFSET", "Chunk offset must be non-negative");
        }
        byte[] existing = readExistingOrEmpty(storageKey);
        if (offset > existing.length) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "INVALID_CHUNK_OFFSET",
                    "Chunk offset exceeds bytes currently stored; resume from bytesReceived",
                    Map.of("expectedMaxOffset", existing.length, "receivedOffset", offset));
        }

        int newLength = (int) Math.max(existing.length, offset + data.length);
        byte[] merged = new byte[newLength];
        System.arraycopy(existing, 0, merged, 0, existing.length);
        System.arraycopy(data, 0, merged, (int) offset, data.length);

        PutObjectRequest putReq = PutObjectRequest.builder()
                .bucket(bucket)
                .key(storageKey)
                .contentLength((long) merged.length)
                .build();
        s3.putObject(putReq, RequestBody.fromBytes(merged));
        return merged.length;
    }

    @Override
    public long currentSize(String storageKey) {
        try {
            return s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(storageKey).build())
                    .contentLength();
        } catch (NoSuchKeyException e) {
            return 0L;
        }
    }

    @Override
    public String sha256Hex(String storageKey) {
        byte[] bytes = readExistingOrEmpty(storageKey);
        return bytes.length == 0 ? "" : TokenHasher.sha256Hex(bytes);
    }

    @Override
    public byte[] readAll(String storageKey) {
        try {
            return s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(storageKey).build())
                    .asByteArray();
        } catch (NoSuchKeyException e) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BLOB_NOT_FOUND", "Audio payload not found in object store");
        }
    }

    @Override
    public void deleteIfExists(String storageKey) {
        s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(storageKey).build());
    }

    private byte[] readExistingOrEmpty(String storageKey) {
        try {
            return s3.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(storageKey).build())
                    .asByteArray();
        } catch (NoSuchKeyException e) {
            return new byte[0];
        }
    }
}
