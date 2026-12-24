package com.chronis.bookmark.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "chronis")
public record ChronisProperties(Storage storage, Upload upload) {

    public record Storage(String provider, Path baseDir, S3 s3) {
        public Storage {
            if (provider == null || provider.isBlank()) {
                provider = "local";
            }
            if (baseDir == null) {
                baseDir = Path.of("./data/blobs");
            }
            if (s3 == null) {
                s3 = new S3("http://localhost:9000", "us-east-1", "chronis-bookmarks", "minioadmin", "minioadmin");
            }
        }
    }

    public record S3(
            String endpoint,
            String region,
            String bucket,
            String accessKey,
            String secretKey) {
        public S3 {
            if (region == null || region.isBlank()) {
                region = "us-east-1";
            }
            if (bucket == null || bucket.isBlank()) {
                bucket = "chronis-bookmarks";
            }
        }
    }

    public record Upload(long maxPayloadBytes, int staleTtlHours) {
        public Upload {
            if (maxPayloadBytes <= 0) {
                maxPayloadBytes = 10 * 1024 * 1024L;
            }
            if (staleTtlHours <= 0) {
                staleTtlHours = 24;
            }
        }
    }
}
