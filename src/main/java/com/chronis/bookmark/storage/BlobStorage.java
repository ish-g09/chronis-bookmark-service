package com.chronis.bookmark.storage;

public interface BlobStorage {

    /**
     * Writes {@code data} at {@code offset} into the object identified by {@code storageKey}.
     * Writing to an already-written offset is idempotent; writing beyond current file size is rejected.
     *
     * @return current total stored size in bytes after write
     */
    long writeChunk(String storageKey, long offset, byte[] data);

    long currentSize(String storageKey);

    String sha256Hex(String storageKey);

    byte[] readAll(String storageKey);

    void deleteIfExists(String storageKey);
}
