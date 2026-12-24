package com.chronis.bookmark.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "chronis")
public record ChronisProperties(Storage storage, Upload upload) {

    public record Storage(Path baseDir) {
        public Storage {
            if (baseDir == null) {
                baseDir = Path.of("./data/blobs");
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
