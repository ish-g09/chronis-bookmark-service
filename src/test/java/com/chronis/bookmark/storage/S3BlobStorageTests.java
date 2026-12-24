package com.chronis.bookmark.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chronis.bookmark.exception.ApiException;
import com.chronis.bookmark.security.TokenHasher;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

class S3BlobStorageTests {

    private final Map<String, byte[]> fakeBucket = new HashMap<>();
    private S3BlobStorage storage;

    @BeforeEach
    void setUp() {
        S3Client s3 = mock(S3Client.class);

        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(inv -> {
            PutObjectRequest req = inv.getArgument(0);
            RequestBody body = inv.getArgument(1);
            try (var in = body.contentStreamProvider().newStream()) {
                fakeBucket.put(req.key(), in.readAllBytes());
            }
            return PutObjectResponse.builder().build();
        });

        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenAnswer(inv -> {
            GetObjectRequest req = inv.getArgument(0);
            byte[] data = fakeBucket.get(req.key());
            if (data == null) {
                throw NoSuchKeyException.builder().message("missing").build();
            }
            return ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), data);
        });

        when(s3.headObject(any(HeadObjectRequest.class))).thenAnswer(inv -> {
            HeadObjectRequest req = inv.getArgument(0);
            byte[] data = fakeBucket.get(req.key());
            if (data == null) {
                throw NoSuchKeyException.builder().message("missing").build();
            }
            return HeadObjectResponse.builder().contentLength((long) data.length).build();
        });

        when(s3.deleteObject(any(DeleteObjectRequest.class))).thenAnswer(inv -> {
            DeleteObjectRequest req = inv.getArgument(0);
            fakeBucket.remove(req.key());
            return DeleteObjectResponse.builder().build();
        });

        storage = new S3BlobStorage(s3, "chronis-test-bucket");
    }

    @Test
    void writesResumableChunksIdempotentlyAndRejectsGaps() {
        String key = "owner/device/event.bin";
        byte[] part1 = "hello-".getBytes(StandardCharsets.UTF_8);
        byte[] part2 = "chronis".getBytes(StandardCharsets.UTF_8);

        assertThat(storage.currentSize(key)).isZero();
        assertThat(storage.writeChunk(key, 0, part1)).isEqualTo(6L);

        // Gap beyond stored offset is rejected
        assertThatThrownBy(() -> storage.writeChunk(key, 10, part2))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("exceeds bytes currently stored");

        // Appending at exact offset + retrying the same chunk at offset 6 stays idempotent
        assertThat(storage.writeChunk(key, 6, part2)).isEqualTo(13L);
        assertThat(storage.writeChunk(key, 6, part2)).isEqualTo(13L);

        byte[] expected = "hello-chronis".getBytes(StandardCharsets.UTF_8);
        assertThat(storage.readAll(key)).isEqualTo(expected);
        assertThat(storage.sha256Hex(key)).isEqualTo(TokenHasher.sha256Hex(expected));

        storage.deleteIfExists(key);
        assertThat(storage.currentSize(key)).isZero();
    }
}
