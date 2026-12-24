package com.chronis.bookmark.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Generates privacy-preserving synthetic pendant events for the ML team.
 * Contains zero real user IDs, device tokens, raw audio, or private transcripts.
 */
@Service
public class SyntheticEventService {

    private static final List<String> CATEGORIES = List.of(
            "DECISION_COMMITMENT",
            "ACTION_ITEM",
            "MEETING_HIGHLIGHT",
            "IDEA_CAPTURE",
            "FOLLOW_UP_REMINDER");

    private static final List<String> NETWORK_TYPES = List.of("BLE_WIFI", "BLE_LTE", "WIFI_DIRECT");
    private static final List<String> FIRMWARES = List.of("1.2.0", "1.3.1", "1.4.0");

    private final Clock clock;

    public SyntheticEventService(Clock clock) {
        this.clock = clock;
    }

    public List<SyntheticBookmarkEvent> generateBatch(int count, long seed) {
        int safeCount = Math.max(1, Math.min(count, 200));
        Random rng = new Random(seed);
        Instant baseTime = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        List<SyntheticBookmarkEvent> events = new ArrayList<>(safeCount);

        for (int i = 0; i < safeCount; i++) {
            String anonDevice = "syn-pendant-" + String.format("%04d", rng.nextInt(1000));
            String category = CATEGORIES.get(rng.nextInt(CATEGORIES.size()));
            String networkType = NETWORK_TYPES.get(rng.nextInt(NETWORK_TYPES.size()));
            String firmware = FIRMWARES.get(rng.nextInt(FIRMWARES.size()));
            int durationMs = 2_000 + rng.nextInt(58_000);
            long payloadBytes = 4_096L + (long) (durationMs * 2L);
            int batteryPercent = 15 + rng.nextInt(86);
            int retryCount = rng.nextInt(10) < 7 ? 0 : 1 + rng.nextInt(3);
            boolean disconnectRecovered = retryCount > 0;
            Instant capturedAt = baseTime.minusSeconds(rng.nextInt(86_400 * 7));

            events.add(new SyntheticBookmarkEvent(
                    UUID.nameUUIDFromBytes(("syn-" + seed + "-" + i).getBytes()),
                    anonDevice,
                    category,
                    durationMs,
                    payloadBytes,
                    batteryPercent,
                    networkType,
                    firmware,
                    retryCount,
                    disconnectRecovered,
                    capturedAt,
                    true));
        }
        return events;
    }

    public record SyntheticBookmarkEvent(
            UUID syntheticEventId,
            String pseudonymizedDeviceId,
            String decisionCategory,
            int durationMs,
            long payloadBytes,
            int batteryPercent,
            String networkType,
            String firmwareVersion,
            int uploadRetryCount,
            boolean disconnectRecovered,
            Instant capturedAt,
            boolean synthetic) {
    }
}
