package com.chronis.bookmark;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronis.bookmark.repository.BookmarkRepository;
import com.chronis.bookmark.security.TokenHasher;
import com.chronis.bookmark.service.StaleUploadCleanupService;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChronisBookmarkIntegrationTests {

    private static final Path TEST_BLOB_DIR = createTempBlobDir();

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private BookmarkRepository bookmarkRepository;

    @Autowired
    private StaleUploadCleanupService staleUploadCleanupService;

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void configureTestStorage(DynamicPropertyRegistry registry) {
        registry.add("chronis.storage.base-dir", () -> TEST_BLOB_DIR.toString());
    }

    private static Path createTempBlobDir() {
        try {
            Path dir = Files.createTempDirectory("chronis-test-blobs-");
            dir.toFile().deleteOnExit();
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void survivesMidUploadDisconnectAndProducesBookmarkExactlyOnce() throws Exception {
        TestOwner owner = registerOwner("maya-" + UUID.randomUUID() + "@chronis.dev", "Maya Lin");
        TestPendant pendant = registerPendant(owner.apiToken(), "CHR-PENDANT-" + UUID.randomUUID(), "1.4.0");

        byte[] fullRecording = buildTestRecording(2400);
        String expectedSha = TokenHasher.sha256Hex(fullRecording);
        UUID clientEventId = UUID.randomUUID();
        Instant capturedAt = Instant.parse("2026-12-24T07:15:00Z");

        String initBody = """
                {
                  "clientEventId": "%s",
                  "title": "Architecture decision: resumable pendant sync",
                  "transcriptSummary": "Chose server-verified chunk offsets plus unique event keys.",
                  "contentType": "audio/ogg",
                  "expectedBytes": %d,
                  "expectedSha256": "%s",
                  "durationMs": 12500,
                  "capturedAt": "%s",
                  "batteryPercent": 84,
                  "firmwareVersion": "1.4.0"
                }
                """.formatted(clientEventId, fullRecording.length, expectedSha, capturedAt);

        // 1. Pendant initiates upload
        HttpResponse<String> initResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        assertThat(initResp.statusCode()).isEqualTo(201);
        JsonNode initJson = json.readTree(initResp.body());
        String uploadId = initJson.get("uploadId").asText();
        assertThat(initJson.get("resumed").asBoolean()).isFalse();
        assertThat(initJson.get("bytesReceived").asLong()).isZero();

        // 2. Pendant uploads first 1000 bytes, then connection drops mid-upload!
        byte[] firstHalf = Arrays.copyOfRange(fullRecording, 0, 1000);
        HttpResponse<String> chunk1Resp = putChunk(uploadId, pendant, 0L, firstHalf);
        assertThat(chunk1Resp.statusCode()).isEqualTo(200);
        assertThat(json.readTree(chunk1Resp.body()).get("bytesReceived").asLong()).isEqualTo(1000L);

        // Verify partial upload has NOT created a visible bookmark
        HttpResponse<String> preFinalizeList = getAuthorized("/api/v1/bookmarks", owner.apiToken());
        assertThat(preFinalizeList.statusCode()).isEqualTo(200);
        assertThat(json.readTree(preFinalizeList.body()).size()).isZero();

        // Verify premature finalize fails clearly with 422 INCOMPLETE_UPLOAD
        HttpResponse<String> prematureFinalize = postDeviceJson(
                "/api/v1/uploads/" + uploadId + "/finalize", pendant, "");
        assertThat(prematureFinalize.statusCode()).isEqualTo(422);
        assertThat(json.readTree(prematureFinalize.body()).get("errorCode").asText())
                .isEqualTo("INCOMPLETE_UPLOAD");

        // 3. Pendant reconnects and retries init with the exact same clientEventId
        HttpResponse<String> resumeResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        assertThat(resumeResp.statusCode()).isEqualTo(200);
        JsonNode resumeJson = json.readTree(resumeResp.body());
        assertThat(resumeJson.get("uploadId").asText()).isEqualTo(uploadId);
        assertThat(resumeJson.get("resumed").asBoolean()).isTrue();
        long resumeOffset = resumeJson.get("bytesReceived").asLong();
        assertThat(resumeOffset).isEqualTo(1000L);

        // 4. Pendant resumes from bytesReceived (1000..2400) and finalizes
        byte[] remainingBytes = Arrays.copyOfRange(fullRecording, (int) resumeOffset, fullRecording.length);
        HttpResponse<String> chunk2Resp = putChunk(uploadId, pendant, resumeOffset, remainingBytes);
        assertThat(chunk2Resp.statusCode()).isEqualTo(200);
        assertThat(json.readTree(chunk2Resp.body()).get("bytesReceived").asLong())
                .isEqualTo(fullRecording.length);

        HttpResponse<String> finalizeResp = postDeviceJson(
                "/api/v1/uploads/" + uploadId + "/finalize", pendant, "");
        assertThat(finalizeResp.statusCode()).isEqualTo(201);
        JsonNode bookmarkNode = json.readTree(finalizeResp.body());
        String bookmarkId = bookmarkNode.get("id").asText();
        assertThat(bookmarkNode.get("deduplicated").asBoolean()).isFalse();
        assertThat(bookmarkNode.get("audioSha256").asText()).isEqualTo(expectedSha);

        // 5. Network drops finalize ACK: pendant retries finalize AND init again
        HttpResponse<String> retryFinalizeResp = postDeviceJson(
                "/api/v1/uploads/" + uploadId + "/finalize", pendant, "");
        assertThat(retryFinalizeResp.statusCode()).isEqualTo(200);
        JsonNode retryNode = json.readTree(retryFinalizeResp.body());
        assertThat(retryNode.get("id").asText()).isEqualTo(bookmarkId);
        assertThat(retryNode.get("deduplicated").asBoolean()).isTrue();

        HttpResponse<String> postCompleteInit = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        assertThat(postCompleteInit.statusCode()).isEqualTo(200);
        assertThat(json.readTree(postCompleteInit.body()).get("bookmarkId").asText()).isEqualTo(bookmarkId);

        // 6. Owner sees strictly ONE bookmark and byte-exact audio payload + full lifecycle trace
        HttpResponse<String> listResp = getAuthorized("/api/v1/bookmarks", owner.apiToken());
        assertThat(listResp.statusCode()).isEqualTo(200);
        JsonNode bookmarks = json.readTree(listResp.body());
        assertThat(bookmarks.size()).isEqualTo(1);
        assertThat(bookmarks.get(0).get("id").asText()).isEqualTo(bookmarkId);
        assertThat(bookmarkRepository.countByDeviceIdAndClientEventId(pendant.deviceId(), clientEventId))
                .isEqualTo(1L);

        HttpResponse<byte[]> audioResp = getAuthorizedBytes(
                "/api/v1/bookmarks/" + bookmarkId + "/audio", owner.apiToken());
        assertThat(audioResp.statusCode()).isEqualTo(200);
        assertThat(audioResp.body()).isEqualTo(fullRecording);

        HttpResponse<String> traceResp = getAuthorized(
                "/api/v1/bookmarks/" + bookmarkId + "/trace", owner.apiToken());
        assertThat(traceResp.statusCode()).isEqualTo(200);
        assertThat(json.readTree(traceResp.body()).size()).isGreaterThanOrEqualTo(5);
    }

    @Test
    void anotherAccountCannotReadAudioOrMutateOwnersBookmark() throws Exception {
        TestOwner alice = registerOwner("alice-" + UUID.randomUUID() + "@chronis.dev", "Alice");
        TestOwner mallory = registerOwner("mallory-" + UUID.randomUUID() + "@chronis.dev", "Mallory");
        TestPendant alicePendant = registerPendant(alice.apiToken(), "CHR-ALICE-" + UUID.randomUUID(), "1.4.0");

        String bookmarkId = uploadCompleteBookmark(alicePendant, "Private hiring decision", "Keep confidential");

        // Mallory's own list must not include Alice's bookmark
        HttpResponse<String> malloryList = getAuthorized("/api/v1/bookmarks", mallory.apiToken());
        assertThat(malloryList.statusCode()).isEqualTo(200);
        assertThat(json.readTree(malloryList.body()).size()).isZero();

        // Mallory cannot read Alice's bookmark metadata by ID
        HttpResponse<String> malloryGet = getAuthorized(
                "/api/v1/bookmarks/" + bookmarkId, mallory.apiToken());
        assertThat(malloryGet.statusCode()).isEqualTo(403);
        assertThat(json.readTree(malloryGet.body()).get("errorCode").asText())
                .isEqualTo("BOOKMARK_ACCESS_DENIED");

        // Mallory cannot stream Alice's raw audio
        HttpResponse<String> malloryAudio = getAuthorized(
                "/api/v1/bookmarks/" + bookmarkId + "/audio", mallory.apiToken());
        assertThat(malloryAudio.statusCode()).isEqualTo(403);

        // Mallory cannot alter visibility of Alice's bookmark
        HttpResponse<String> malloryPatch = patchAuthorizedJson(
                "/api/v1/bookmarks/" + bookmarkId + "/visibility",
                mallory.apiToken(),
                "{\"visibility\":\"SHARED\"}");
        assertThat(malloryPatch.statusCode()).isEqualTo(403);

        // Alice can read and share her own bookmark
        HttpResponse<String> alicePatch = patchAuthorizedJson(
                "/api/v1/bookmarks/" + bookmarkId + "/visibility",
                alice.apiToken(),
                "{\"visibility\":\"SHARED\"}");
        assertThat(alicePatch.statusCode()).isEqualTo(200);
        assertThat(json.readTree(alicePatch.body()).get("visibility").asText()).isEqualTo("SHARED");
    }

    @Test
    void revokedDeviceIsImmediatelyBlockedFromUploadingOrFinalizing() throws Exception {
        TestOwner owner = registerOwner("revoker-" + UUID.randomUUID() + "@chronis.dev", "Devon");
        TestPendant pendant = registerPendant(owner.apiToken(), "CHR-LOST-" + UUID.randomUUID(), "1.3.1");

        byte[] payload = buildTestRecording(512);
        String initBody = """
                {
                  "clientEventId": "%s",
                  "title": "Before pendant lost",
                  "expectedBytes": %d,
                  "expectedSha256": "%s",
                  "durationMs": 4000,
                  "capturedAt": "2026-12-24T08:00:00Z"
                }
                """.formatted(UUID.randomUUID(), payload.length, TokenHasher.sha256Hex(payload));

        HttpResponse<String> initResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        assertThat(initResp.statusCode()).isEqualTo(201);
        String uploadId = json.readTree(initResp.body()).get("uploadId").asText();

        // Owner revokes lost pendant
        HttpResponse<String> revokeResp = postAuthorizedJson(
                "/api/v1/devices/" + pendant.deviceId() + "/revoke", owner.apiToken(), "");
        assertThat(revokeResp.statusCode()).isEqualTo(200);
        assertThat(json.readTree(revokeResp.body()).get("status").asText()).isEqualTo("REVOKED");

        // Revoked pendant cannot send chunks, finalize, or start new uploads
        HttpResponse<String> chunkAfterRevoke = putChunk(uploadId, pendant, 0L, payload);
        assertThat(chunkAfterRevoke.statusCode()).isEqualTo(403);
        assertThat(json.readTree(chunkAfterRevoke.body()).get("errorCode").asText())
                .isEqualTo("DEVICE_REVOKED");

        HttpResponse<String> finalizeAfterRevoke = postDeviceJson(
                "/api/v1/uploads/" + uploadId + "/finalize", pendant, "");
        assertThat(finalizeAfterRevoke.statusCode()).isEqualTo(403);
        assertThat(json.readTree(finalizeAfterRevoke.body()).get("errorCode").asText())
                .isEqualTo("DEVICE_REVOKED");
    }

    @Test
    void rejectsInvalidDataCorruptedChecksumsAndIdempotencyConflicts() throws Exception {
        TestOwner owner = registerOwner("validator-" + UUID.randomUUID() + "@chronis.dev", "Priya");
        TestPendant pendant = registerPendant(owner.apiToken(), "CHR-VAL-" + UUID.randomUUID(), "1.4.0");

        // 1. Validation error on malformed init payload
        String invalidInit = """
                {
                  "title": "",
                  "expectedBytes": -50,
                  "expectedSha256": "not-a-sha256",
                  "durationMs": 0
                }
                """;
        HttpResponse<String> badInitResp = postDeviceJson("/api/v1/uploads/init", pendant, invalidInit);
        assertThat(badInitResp.statusCode()).isEqualTo(400);
        JsonNode badInitJson = json.readTree(badInitResp.body());
        assertThat(badInitJson.get("errorCode").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(badInitJson.get("fieldErrors").has("expectedBytes")).isTrue();
        assertThat(badInitJson.get("fieldErrors").has("expectedSha256")).isTrue();

        // 2. Corrupted bytes fail SHA-256 verification on finalize and never create a bookmark
        byte[] cleanBytes = buildTestRecording(600);
        String expectedSha = TokenHasher.sha256Hex(cleanBytes);
        UUID eventId = UUID.randomUUID();
        String validInit = """
                {
                  "clientEventId": "%s",
                  "title": "Checksum test",
                  "expectedBytes": %d,
                  "expectedSha256": "%s",
                  "durationMs": 3200,
                  "capturedAt": "2026-12-24T09:00:00Z"
                }
                """.formatted(eventId, cleanBytes.length, expectedSha);

        HttpResponse<String> initResp = postDeviceJson("/api/v1/uploads/init", pendant, validInit);
        assertThat(initResp.statusCode()).isEqualTo(201);
        String uploadId = json.readTree(initResp.body()).get("uploadId").asText();

        byte[] corruptedBytes = Arrays.copyOf(cleanBytes, cleanBytes.length);
        corruptedBytes[42] ^= (byte) 0xFF;
        assertThat(putChunk(uploadId, pendant, 0L, corruptedBytes).statusCode()).isEqualTo(200);

        HttpResponse<String> corruptedFinalize = postDeviceJson(
                "/api/v1/uploads/" + uploadId + "/finalize", pendant, "");
        assertThat(corruptedFinalize.statusCode()).isEqualTo(422);
        assertThat(json.readTree(corruptedFinalize.body()).get("errorCode").asText())
                .isEqualTo("CHECKSUM_MISMATCH");
        assertThat(bookmarkRepository.countByDeviceIdAndClientEventId(pendant.deviceId(), eventId)).isZero();

        // 3. Reusing the same clientEventId with a different payload size/hash returns 409 IDEMPOTENCY_CONFLICT
        String conflictingInit = """
                {
                  "clientEventId": "%s",
                  "title": "Conflicting payload",
                  "expectedBytes": 999,
                  "expectedSha256": "%s",
                  "durationMs": 3200,
                  "capturedAt": "2026-12-24T09:00:00Z"
                }
                """.formatted(eventId, expectedSha);
        HttpResponse<String> conflictResp = postDeviceJson("/api/v1/uploads/init", pendant, conflictingInit);
        assertThat(conflictResp.statusCode()).isEqualTo(409);
        assertThat(json.readTree(conflictResp.body()).get("errorCode").asText())
                .isEqualTo("IDEMPOTENCY_CONFLICT");
    }

    @Test
    void concurrentDuplicateFinalizeRequestsCreateSingleBookmark() throws Exception {
        TestOwner owner = registerOwner("race-" + UUID.randomUUID() + "@chronis.dev", "Kiran");
        TestPendant pendant = registerPendant(owner.apiToken(), "CHR-RACE-" + UUID.randomUUID(), "1.4.0");

        byte[] payload = buildTestRecording(1024);
        UUID eventId = UUID.randomUUID();
        String initBody = """
                {
                  "clientEventId": "%s",
                  "title": "Concurrent finalize race",
                  "expectedBytes": %d,
                  "expectedSha256": "%s",
                  "durationMs": 5000,
                  "capturedAt": "2026-12-24T09:30:00Z"
                }
                """.formatted(eventId, payload.length, TokenHasher.sha256Hex(payload));

        HttpResponse<String> initResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        String uploadId = json.readTree(initResp.body()).get("uploadId").asText();
        assertThat(putChunk(uploadId, pendant, 0L, payload).statusCode()).isEqualTo(200);

        int workers = 6;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
        for (int i = 0; i < workers; i++) {
            tasks.add(() -> {
                startGate.await();
                return postDeviceJson("/api/v1/uploads/" + uploadId + "/finalize", pendant, "");
            });
        }

        List<Future<HttpResponse<String>>> futures = new ArrayList<>();
        for (Callable<HttpResponse<String>> task : tasks) {
            futures.add(pool.submit(task));
        }
        startGate.countDown();

        List<String> returnedBookmarkIds = new ArrayList<>();
        for (Future<HttpResponse<String>> f : futures) {
            HttpResponse<String> resp = f.get();
            assertThat(resp.statusCode()).isIn(200, 201);
            returnedBookmarkIds.add(json.readTree(resp.body()).get("id").asText());
        }
        pool.shutdown();

        assertThat(returnedBookmarkIds).hasSize(workers);
        assertThat(returnedBookmarkIds.stream().distinct().count()).isEqualTo(1L);
        assertThat(bookmarkRepository.countByDeviceIdAndClientEventId(pendant.deviceId(), eventId))
                .isEqualTo(1L);
    }

    @Test
    void syntheticEventsEndpointProvidesPrivacySafeMlTelemetry() throws Exception {
        TestOwner owner = registerOwner("secret.owner-" + UUID.randomUUID() + "@chronis.dev", "Secret Owner");
        TestPendant pendant = registerPendant(owner.apiToken(), "CHR-PRIV-" + UUID.randomUUID(), "1.4.0");
        uploadCompleteBookmark(pendant, "Ultra private medical decision", "Sensitive private transcript");

        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri("/api/v1/ml/synthetic-events?count=12&seed=777"))
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());

        assertThat(resp.statusCode()).isEqualTo(200);
        String body = resp.body();
        assertThat(body).doesNotContain("secret.owner");
        assertThat(body).doesNotContain("Ultra private medical decision");
        assertThat(body).doesNotContain("Sensitive private transcript");
        assertThat(body).doesNotContain(owner.userId().toString());
        assertThat(body).doesNotContain(pendant.deviceId().toString());

        JsonNode arr = json.readTree(body);
        assertThat(arr.size()).isEqualTo(12);
        for (JsonNode item : arr) {
            assertThat(item.get("synthetic").asBoolean()).isTrue();
            assertThat(item.get("pseudonymizedDeviceId").asText()).startsWith("syn-pendant-");
            assertThat(item.get("durationMs").asInt()).isPositive();
        }
    }

    @Test
    void midStreamSocketDropAndBadChunkChecksumDoNotAdvanceOffset() throws Exception {
        TestOwner owner = registerOwner("tcpdrop-" + UUID.randomUUID() + "@chronis.dev", "Rohan");
        TestPendant pendant = registerPendant(owner.apiToken(), "CHR-TCP-" + UUID.randomUUID(), "1.4.0");

        byte[] payload = buildTestRecording(800);
        String expectedSha = TokenHasher.sha256Hex(payload);
        UUID eventId = UUID.randomUUID();
        String initBody = """
                {
                  "clientEventId": "%s",
                  "title": "TCP reset mid-chunk test",
                  "expectedBytes": %d,
                  "expectedSha256": "%s",
                  "durationMs": 4200,
                  "capturedAt": "2026-12-25T03:00:00Z"
                }
                """.formatted(eventId, payload.length, expectedSha);

        HttpResponse<String> initResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        String uploadId = json.readTree(initResp.body()).get("uploadId").asText();

        // 1. Open raw TCP socket, declare Content-Length: 800, write only 220 bytes, then drop socket
        try (Socket rawSocket = new Socket("localhost", port)) {
            OutputStream out = rawSocket.getOutputStream();
            String rawHeaders = "PUT /api/v1/uploads/" + uploadId + "/chunks HTTP/1.1\r\n"
                    + "Host: localhost:" + port + "\r\n"
                    + "X-Device-Id: " + pendant.deviceId() + "\r\n"
                    + "X-Device-Token: " + pendant.deviceToken() + "\r\n"
                    + "X-Upload-Offset: 0\r\n"
                    + "Content-Type: application/octet-stream\r\n"
                    + "Content-Length: 800\r\n\r\n";
            out.write(rawHeaders.getBytes(StandardCharsets.US_ASCII));
            out.write(payload, 0, 220);
            out.flush();
        }
        Thread.sleep(150);

        // 2. Also send a full-length chunk with a mismatched X-Chunk-Sha256
        HttpRequest badChunkReq = HttpRequest.newBuilder()
                .uri(uri("/api/v1/uploads/" + uploadId + "/chunks"))
                .header("Content-Type", "application/octet-stream")
                .header("X-Device-Id", pendant.deviceId().toString())
                .header("X-Device-Token", pendant.deviceToken())
                .header("X-Upload-Offset", "0")
                .header("X-Chunk-Sha256", "0".repeat(64))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        HttpResponse<String> badChunkResp = http.send(badChunkReq, HttpResponse.BodyHandlers.ofString());
        assertThat(badChunkResp.statusCode()).isEqualTo(422);
        assertThat(json.readTree(badChunkResp.body()).get("errorCode").asText())
                .isEqualTo("CHUNK_CHECKSUM_MISMATCH");

        // 3. Verify bytesReceived is still 0 (no partial/corrupted bytes persisted)
        HttpResponse<String> statusResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        assertThat(json.readTree(statusResp.body()).get("bytesReceived").asLong()).isZero();

        // 4. Send valid chunk with matching X-Chunk-Sha256 and finalize
        HttpRequest goodChunkReq = HttpRequest.newBuilder()
                .uri(uri("/api/v1/uploads/" + uploadId + "/chunks"))
                .header("Content-Type", "application/octet-stream")
                .header("X-Device-Id", pendant.deviceId().toString())
                .header("X-Device-Token", pendant.deviceToken())
                .header("X-Upload-Offset", "0")
                .header("X-Chunk-Sha256", expectedSha)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        assertThat(http.send(goodChunkReq, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        assertThat(postDeviceJson("/api/v1/uploads/" + uploadId + "/finalize", pendant, "").statusCode())
                .isEqualTo(201);
    }

    @Test
    void staleUploadReaperCleansAbandonedPartialBlobsWithoutTouchingCompletedBookmarks() throws Exception {
        TestOwner owner = registerOwner("reaper-" + UUID.randomUUID() + "@chronis.dev", "Sana");
        TestPendant pendant = registerPendant(owner.apiToken(), "CHR-REAP-" + UUID.randomUUID(), "1.4.0");

        // 1. Completed bookmark that must stay intact
        String completedBookmarkId = uploadCompleteBookmark(pendant, "Keep this recording", "Completed upload");

        // 2. Abandoned half-uploaded session
        byte[] abandonedAudio = buildTestRecording(1000);
        String initBody = """
                {
                  "clientEventId": "%s",
                  "title": "Abandoned upload",
                  "expectedBytes": %d,
                  "expectedSha256": "%s",
                  "durationMs": 5000,
                  "capturedAt": "2026-12-25T03:10:00Z"
                }
                """.formatted(UUID.randomUUID(), abandonedAudio.length, TokenHasher.sha256Hex(abandonedAudio));
        HttpResponse<String> initResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        String abandonedUploadId = json.readTree(initResp.body()).get("uploadId").asText();
        assertThat(putChunk(abandonedUploadId, pendant, 0L, Arrays.copyOf(abandonedAudio, 400)).statusCode())
                .isEqualTo(200);

        // 3. Run reaper with future cutoff to expire in-progress sessions
        int cleaned = staleUploadCleanupService.expireAbandonedSessions(Instant.now().plusSeconds(60));
        assertThat(cleaned).isGreaterThanOrEqualTo(1);

        // 4. Completed bookmark audio is still readable; re-init on expired upload restarts cleanly from 0
        HttpResponse<byte[]> completedAudio = getAuthorizedBytes(
                "/api/v1/bookmarks/" + completedBookmarkId + "/audio", owner.apiToken());
        assertThat(completedAudio.statusCode()).isEqualTo(200);
        assertThat(completedAudio.body()).hasSize(768);

        HttpResponse<String> reopenResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        assertThat(reopenResp.statusCode()).isEqualTo(200);
        assertThat(json.readTree(reopenResp.body()).get("bytesReceived").asLong()).isZero();
    }

    @Test
    void selectiveShareLinksRevokeCleanlyAndTwinContextExcludesPrivateMemories() throws Exception {
        TestOwner owner = registerOwner("twin-" + UUID.randomUUID() + "@chronis.dev", "Neha");
        TestPendant pendant = registerPendant(owner.apiToken(), "CHR-TWIN-" + UUID.randomUUID(), "1.4.0");

        String privateId = uploadCompleteBookmark(pendant, "Personal journal note", "Keep strictly private");
        String sharedId = uploadCompleteBookmark(pendant, "Team sprint commitment", "Approved for digital twin");

        // Opt only the second bookmark into SHARED visibility
        assertThat(patchAuthorizedJson(
                "/api/v1/bookmarks/" + sharedId + "/visibility",
                owner.apiToken(),
                "{\"visibility\":\"SHARED\"}").statusCode()).isEqualTo(200);

        // Digital twin context must contain ONLY the SHARED memory
        HttpResponse<String> twinResp = getAuthorized("/api/v1/twin/context", owner.apiToken());
        assertThat(twinResp.statusCode()).isEqualTo(200);
        JsonNode twinItems = json.readTree(twinResp.body());
        assertThat(twinItems.size()).isEqualTo(1);
        assertThat(twinItems.get(0).get("id").asText()).isEqualTo(sharedId);
        assertThat(twinResp.body()).doesNotContain(privateId);
        assertThat(twinResp.body()).doesNotContain("Personal journal note");

        // Owner creates a scoped share token for a single bookmark, recipient reads it, then owner revokes it
        HttpResponse<String> createShareResp = postAuthorizedJson(
                "/api/v1/bookmarks/" + sharedId + "/shares",
                owner.apiToken(),
                "{\"ttlMinutes\":30}");
        assertThat(createShareResp.statusCode()).isEqualTo(201);
        JsonNode shareJson = json.readTree(createShareResp.body());
        String shareId = shareJson.get("shareId").asText();
        String shareToken = shareJson.get("shareToken").asText();

        HttpRequest publicRead = HttpRequest.newBuilder()
                .uri(uri("/api/v1/shared/" + shareToken))
                .GET()
                .build();
        HttpResponse<String> readBeforeRevoke = http.send(publicRead, HttpResponse.BodyHandlers.ofString());
        assertThat(readBeforeRevoke.statusCode()).isEqualTo(200);
        assertThat(json.readTree(readBeforeRevoke.body()).get("title").asText())
                .isEqualTo("Team sprint commitment");

        HttpRequest deleteShare = HttpRequest.newBuilder()
                .uri(uri("/api/v1/shares/" + shareId))
                .header("Authorization", "Bearer " + owner.apiToken())
                .DELETE()
                .build();
        assertThat(http.send(deleteShare, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);

        HttpResponse<String> readAfterRevoke = http.send(publicRead, HttpResponse.BodyHandlers.ofString());
        assertThat(readAfterRevoke.statusCode()).isEqualTo(410);
        assertThat(json.readTree(readAfterRevoke.body()).get("errorCode").asText())
                .isEqualTo("SHARE_REVOKED_OR_EXPIRED");
    }

    // --- Test helpers ---

    private record TestOwner(UUID userId, String apiToken) {}

    private record TestPendant(UUID deviceId, String deviceToken) {}

    private TestOwner registerOwner(String email, String displayName) throws Exception {
        String body = """
                {"email":"%s","displayName":"%s"}
                """.formatted(email, displayName);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri("/api/v1/users"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(201);
        JsonNode node = json.readTree(resp.body());
        return new TestOwner(
                UUID.fromString(node.get("userId").asText()),
                node.get("apiToken").asText());
    }

    private TestPendant registerPendant(String userToken, String serial, String firmware) throws Exception {
        String body = """
                {"hardwareSerial":"%s","firmwareVersion":"%s"}
                """.formatted(serial, firmware);
        HttpResponse<String> resp = postAuthorizedJson("/api/v1/devices", userToken, body);
        assertThat(resp.statusCode()).isEqualTo(201);
        JsonNode node = json.readTree(resp.body());
        return new TestPendant(
                UUID.fromString(node.get("deviceId").asText()),
                node.get("deviceToken").asText());
    }

    private String uploadCompleteBookmark(TestPendant pendant, String title, String summary) throws Exception {
        byte[] audio = buildTestRecording(768);
        String initBody = """
                {
                  "clientEventId": "%s",
                  "title": "%s",
                  "transcriptSummary": "%s",
                  "expectedBytes": %d,
                  "expectedSha256": "%s",
                  "durationMs": 6400,
                  "capturedAt": "2026-12-24T10:00:00Z"
                }
                """.formatted(UUID.randomUUID(), title, summary, audio.length, TokenHasher.sha256Hex(audio));
        HttpResponse<String> initResp = postDeviceJson("/api/v1/uploads/init", pendant, initBody);
        assertThat(initResp.statusCode()).isEqualTo(201);
        String uploadId = json.readTree(initResp.body()).get("uploadId").asText();
        assertThat(putChunk(uploadId, pendant, 0L, audio).statusCode()).isEqualTo(200);
        HttpResponse<String> finResp = postDeviceJson(
                "/api/v1/uploads/" + uploadId + "/finalize", pendant, "");
        assertThat(finResp.statusCode()).isEqualTo(201);
        return json.readTree(finResp.body()).get("id").asText();
    }

    private HttpResponse<String> postDeviceJson(String path, TestPendant pendant, String jsonBody) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(path))
                .header("Content-Type", "application/json")
                .header("X-Device-Id", pendant.deviceId().toString())
                .header("X-Device-Token", pendant.deviceToken())
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> putChunk(String uploadId, TestPendant pendant, long offset, byte[] bytes)
            throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri("/api/v1/uploads/" + uploadId + "/chunks"))
                .header("Content-Type", "application/octet-stream")
                .header("X-Device-Id", pendant.deviceId().toString())
                .header("X-Device-Token", pendant.deviceToken())
                .header("X-Upload-Offset", Long.toString(offset))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getAuthorized(String path, String bearerToken) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(path))
                .header("Authorization", "Bearer " + bearerToken)
                .GET()
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<byte[]> getAuthorizedBytes(String path, String bearerToken) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(path))
                .header("Authorization", "Bearer " + bearerToken)
                .GET()
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<String> postAuthorizedJson(String path, String bearerToken, String jsonBody)
            throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(path))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> patchAuthorizedJson(String path, String bearerToken, String jsonBody)
            throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(uri(path))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static byte[] buildTestRecording(int length) {
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) ((i * 31 + 17) & 0xFF);
        }
        return out;
    }
}
