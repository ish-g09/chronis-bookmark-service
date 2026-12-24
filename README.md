# chronis-bookmark-service

Backend service for ingesting bookmark recordings from wearable pendant hardware over unreliable networks. Built with Java 21, Spring Boot, PostgreSQL, Flyway, and pluggable local/S3 blob storage.

## Problem & Approach

Wearable devices drop connections mid-upload (BLE handoffs, weak Wi-Fi/LTE) and frequently retry requests when acknowledgments time out. If an upload endpoint writes directly to the `bookmarks` table on arrival, two things go wrong:
1. Dropped connections leave truncated or unreadable recordings in the user's timeline.
2. Client retries create duplicate bookmarks for the same button press.

To guarantee a bookmark appears **0 times while incomplete** and **1 time once finalized**:
- Every capture event gets a client-generated UUID (`client_event_id`) on the device before upload begins, paired with the recording's byte size and SHA-256 digest.
- Uploads land in an `upload_sessions` staging table and an offset-addressed blob store first. Each `/chunks` call verifies `Content-Length` completion (rejecting mid-stream TCP resets) and optional `X-Chunk-Sha256` per-slice integrity before advancing `bytesReceived`.
- If the connection drops, the device calls `/api/v1/uploads/init` again with the same `client_event_id`. The server returns the existing session and `bytesReceived` so the device resumes from that byte offset.
- `/api/v1/uploads/{id}/finalize` locks the session row (`SELECT ... FOR UPDATE`), verifies total byte length and full-file SHA-256, inserts the `bookmarks` row, and transitions the session to `COMPLETED` in one transaction.
- Both `upload_sessions` and `bookmarks` enforce `UNIQUE (device_id, client_event_id)` in PostgreSQL, so concurrent or repeated retries return the existing bookmark instead of duplicating it.
- Abandoned partial sessions older than the configured TTL are swept by `StaleUploadCleanupService`, reclaiming partial blobs without touching `COMPLETED` recordings.

## System Design

```mermaid
flowchart LR
    Pendant["Pendant Firmware"]
    Owner["Owner Client"]
    Twin["Digital Twin / Share Consumer"]
    ML["ML Pipeline"]

    subgraph Service["Spring Boot API"]
        Filter["TraceIdFilter (X-Trace-Id)"]
        Auth["AuthService"]
        UploadSvc["UploadService"]
        Reaper["StaleUploadCleanupService"]
        BookmarkSvc["BookmarkService"]
        ShareSvc["ShareAndTwinService"]
        SynSvc["SyntheticEventService"]
    end

    PG[("PostgreSQL 16")]
    Blobs[("BlobStorage (Local FS | S3/MinIO)")]

    Pendant -->|"X-Device-Id + X-Device-Token"| Filter
    Owner -->|"Bearer Token"| Filter
    Twin -->|"Share Token / Bearer"| Filter
    ML -->|"GET /ml/synthetic-events"| SynSvc

    Filter --> Auth
    Auth --> UploadSvc
    Auth --> BookmarkSvc
    Auth --> ShareSvc

    UploadSvc -->|"FOR UPDATE + ACID tx"| PG
    UploadSvc -->|"writeChunk(offset) + sha256"| Blobs
    Reaper -->|"expire stale sessions"| PG
    Reaper -->|"delete partial blobs"| Blobs
    BookmarkSvc -->|"owner_id scoped queries"| PG
    BookmarkSvc -->|"read verified audio"| Blobs
    ShareSvc -->|"SHARED-only & token checks"| PG
```

## Upload State Machine

```mermaid
stateDiagram-v2
    [*] --> INITIATED : POST /uploads/init (new clientEventId)
    INITIATED --> UPLOADING : PUT /uploads/{id}/chunks (valid length + checksum)
    UPLOADING --> UPLOADING : PUT /chunks (next offset or idempotent retry)
    INITIATED --> INITIATED : POST /init retry (returns bytesReceived=0)
    UPLOADING --> UPLOADING : POST /init retry (returns bytesReceived)
    UPLOADING --> UPLOADING : POST /finalize when incomplete (422)
    INITIATED --> FAILED : StaleUploadCleanupService TTL sweep
    UPLOADING --> FAILED : StaleUploadCleanupService TTL sweep
    FAILED --> INITIATED : Late device reconnect reopens from offset 0
    UPLOADING --> COMPLETED : POST /finalize (size + SHA-256 match)
    INITIATED --> COMPLETED : POST /finalize (single-chunk match)
    COMPLETED --> COMPLETED : POST /finalize or /init retry (200 deduplicated)
```

## Database Schema (ERD)

Managed by Flyway (`V1__init_chronis_schema.sql`, `V2__bookmark_share_links.sql`) with `spring.jpa.hibernate.ddl-auto=validate`.

```mermaid
erDiagram
    USERS ||--o{ DEVICES : owns
    USERS ||--o{ UPLOAD_SESSIONS : owns
    USERS ||--o{ BOOKMARKS : owns
    USERS ||--o{ BOOKMARK_SHARES : grants
    DEVICES ||--o{ UPLOAD_SESSIONS : initiates
    DEVICES ||--o{ BOOKMARKS : produces
    UPLOAD_SESSIONS ||--|| BOOKMARKS : promotes_to
    BOOKMARKS ||--o{ BOOKMARK_SHARES : shared_via

    USERS {
        uuid id PK
        varchar email UK
        varchar display_name
        varchar api_token_hash UK
        timestamptz created_at
    }

    DEVICES {
        uuid id PK
        uuid owner_id FK
        varchar hardware_serial UK
        varchar firmware_version
        varchar token_hash
        varchar status "ACTIVE | REVOKED"
        timestamptz revoked_at
    }

    UPLOAD_SESSIONS {
        uuid id PK
        uuid device_id FK "UK(device_id, client_event_id)"
        uuid owner_id FK
        uuid client_event_id "UK(device_id, client_event_id)"
        varchar status "INITIATED | UPLOADING | COMPLETED | FAILED"
        bigint expected_bytes
        bigint bytes_received
        varchar expected_sha256
        varchar storage_key UK
    }

    BOOKMARKS {
        uuid id PK
        uuid owner_id FK
        uuid device_id FK "UK(device_id, client_event_id)"
        uuid upload_session_id FK "UK"
        uuid client_event_id "UK(device_id, client_event_id)"
        varchar audio_sha256
        bigint audio_size_bytes
        varchar visibility "PRIVATE | SHARED"
        timestamptz captured_at
    }

    BOOKMARK_SHARES {
        uuid id PK
        uuid bookmark_id FK
        uuid owner_id FK
        varchar token_hash UK
        timestamptz expires_at
        timestamptz revoked_at
    }
```

An `event_audit_log` table also records lifecycle transitions (`UPLOAD_INITIATED`, `CHUNK_RECEIVED`, `CHUNK_CHECKSUM_MISMATCH`, `UPLOAD_RESUMED`, `UPLOAD_EXPIRED`, `BOOKMARK_CREATED`, `SHARE_LINK_CREATED`, `SHARE_LINK_REVOKED`, `DEVICE_REVOKED`, `BOOKMARK_ACCESS`) committed in `REQUIRES_NEW` transactions so rejected attempts remain traceable.

## Core Class Structure (UML)

```mermaid
classDiagram
    class PendantUploadController {
        +initUpload()
        +uploadChunk()
        +finalizeUpload()
    }

    class OwnerBookmarkController {
        +listBookmarks()
        +getBookmark()
        +downloadAudio()
        +updateVisibility()
        +getAuditTrail()
    }

    class ShareAndTwinController {
        +createShareLink()
        +revokeShareLink()
        +readSharedBookmark()
        +getDigitalTwinContext()
    }

    class UploadService {
        +initOrResumeUpload() UploadSessionResponse
        +uploadChunk() UploadSessionResponse
        +finalizeUpload() BookmarkResponse
    }

    class StaleUploadCleanupService {
        +scheduledSweep()
        +expireAbandonedSessions(cutoff) int
    }

    class ShareAndTwinService {
        +createShareLink() ShareLinkResponse
        +revokeShareLink()
        +resolveSharedBookmark() SharedMemoryView
        +getDigitalTwinContext() List~BookmarkResponse~
    }

    class BlobStorage {
        <<interface>>
        +writeChunk(key, offset, data) long
        +currentSize(key) long
        +sha256Hex(key) String
        +readAll(key) byte[]
        +deleteIfExists(key)
    }

    class LocalFilesystemBlobStorage
    class S3BlobStorage

    PendantUploadController --> UploadService
    OwnerBookmarkController --> BlobStorage
    ShareAndTwinController --> ShareAndTwinService
    UploadService --> BlobStorage
    StaleUploadCleanupService --> BlobStorage
    BlobStorage <|.. LocalFilesystemBlobStorage
    BlobStorage <|.. S3BlobStorage
```

## Key Trade-Offs

| Decision | Chosen Approach | Alternative Considered | Why |
| :--- | :--- | :--- | :--- |
| Deduplication key | `(device_id, client_event_id)` composite unique key | Deduplicating by audio SHA-256 hash | Two distinct short recordings can hash similarly, whereas a per-press UUID scoped to `device_id` uniquely identifies the physical capture event without cross-device collisions. |
| Concurrency control on finalize | Pessimistic row lock (`SELECT ... FOR UPDATE`) + DB `UNIQUE` constraint | Optimistic locking (`@Version`) | Duplicate retries on flaky links are normal, not exceptional. Row locking serializes concurrent finalize calls so the second caller gets a `200 OK` deduplicated response instead of an optimistic lock conflict. |
| Upload transport & storage | API-mediated offset chunks (`X-Upload-Offset`, `X-Chunk-Sha256`) over pluggable `BlobStorage` (`local` or `s3`) | Direct-to-S3 presigned URLs | Routing through the API enforces mid-stream truncation checks and immediate device revocation on every chunk, while `@ConditionalOnProperty` lets deployments swap local disk for S3/MinIO without changing service logic. |
| Device & share credentials | Random 256-bit opaque tokens stored as SHA-256 hashes | Stateless JWTs | Low-power MCUs often lose RTC sync after battery drain (breaking JWT `exp`/`nbf`), and lost pendants or revoked share links need instant server-side revocation (`403` / `410`). |
| Integration test DB | Testcontainers `postgres:16-alpine` | In-memory H2 | H2 handles `FOR UPDATE` locking and `CHECK`/`UNIQUE` constraints differently from PostgreSQL. Running against real Postgres validates the exact Flyway SQL used in production. |

## Endpoints

- `POST /api/v1/users` — create owner account, returns bearer token
- `POST /api/v1/devices` — pair pendant to authenticated owner, returns device token
- `GET /api/v1/devices` — list paired devices
- `POST /api/v1/devices/{deviceId}/revoke` — revoke device credentials immediately
- `POST /api/v1/uploads/init` — create or resume upload session (`X-Device-Id`, `X-Device-Token`)
- `PUT /api/v1/uploads/{uploadId}/chunks` — write binary slice at `X-Upload-Offset` (optional `X-Chunk-Sha256`)
- `POST /api/v1/uploads/{uploadId}/finalize` — verify size + SHA-256 and publish bookmark
- `GET /api/v1/bookmarks` — list owner's bookmarks
- `GET /api/v1/bookmarks/{bookmarkId}` — read bookmark metadata (`403` if owned by another user)
- `GET /api/v1/bookmarks/{bookmarkId}/audio` — download raw audio bytes
- `PATCH /api/v1/bookmarks/{bookmarkId}/visibility` — toggle `PRIVATE` / `SHARED`
- `GET /api/v1/bookmarks/{bookmarkId}/trace` — inspect audit events for a bookmark
- `POST /api/v1/bookmarks/{bookmarkId}/shares` — create time-bounded share token for one bookmark
- `DELETE /api/v1/shares/{shareId}` — revoke a share link immediately (`410 Gone` on subsequent reads)
- `GET /api/v1/shared/{shareToken}` — read shared bookmark summary
- `GET /api/v1/twin/context` — fetch strictly `SHARED` memories approved for the owner's digital twin
- `GET /api/v1/ml/synthetic-events?count=25&seed=42` — generate synthetic telemetry with zero user PII or private audio

Errors use RFC 7807 (`application/problem+json`) with `errorCode` and `traceId`.

## Running Locally

Run the integration and unit test suite (requires Docker for Testcontainers):
```bash
./mvnw test
```

Start PostgreSQL + API via Docker Compose (add `--profile s3` to also run MinIO object storage):
```bash
docker compose up --build -d
```

Simulate a mid-upload disconnect, resume, retry, and cross-account `403` check against a running local instance:
```bash
./scripts/demo_disconnect_recovery.sh
```
