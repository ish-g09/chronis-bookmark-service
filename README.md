# chronis-bookmark-service

Backend service for ingesting bookmark recordings from wearable pendant hardware over unreliable networks. Built with Java 21, Spring Boot, PostgreSQL, and Flyway.

## Problem & Approach

Wearable devices drop connections mid-upload (BLE handoffs, weak Wi-Fi/LTE) and frequently retry requests when acknowledgments time out. If an upload endpoint writes directly to the `bookmarks` table on arrival, two things go wrong:
1. Dropped connections leave truncated or unreadable recordings in the user's timeline.
2. Client retries create duplicate bookmarks for the same button press.

To guarantee a bookmark appears **at most once while incomplete (0)** and **exactly once once finalized (1)**:
- Every capture event gets a client-generated UUID (`client_event_id`) on the device before upload begins, paired with the recording's byte size and SHA-256 digest.
- Uploads land in an `upload_sessions` staging table and an offset-addressed blob file first. No row is inserted into `bookmarks` during chunk transfer.
- If the connection drops, the device calls `/api/v1/uploads/init` again with the same `client_event_id`. The server returns the existing session and `bytesReceived` so the device resumes from that byte offset.
- `/api/v1/uploads/{id}/finalize` locks the session row (`SELECT ... FOR UPDATE`), verifies file length and SHA-256 against the declared values, inserts the `bookmarks` row, and transitions the session to `COMPLETED` in one transaction.
- Both `upload_sessions` and `bookmarks` enforce `UNIQUE (device_id, client_event_id)` in PostgreSQL, so concurrent or repeated retries return the existing bookmark instead of duplicating it.

## System Design

```mermaid
flowchart LR
    Pendant["Pendant Firmware"]
    Owner["Owner Client"]
    ML["ML Pipeline"]

    subgraph Service["Spring Boot API"]
        Filter["TraceIdFilter (X-Trace-Id)"]
        Auth["AuthService"]
        UploadSvc["UploadService"]
        BookmarkSvc["BookmarkService"]
        SynSvc["SyntheticEventService"]
    end

    PG[("PostgreSQL 16")]
    Blobs[("Offset Blob Store")]

    Pendant -->|"X-Device-Id + X-Device-Token"| Filter
    Owner -->|"Bearer Token"| Filter
    ML -->|"GET /ml/synthetic-events"| SynSvc

    Filter --> Auth
    Auth --> UploadSvc
    Auth --> BookmarkSvc

    UploadSvc -->|"FOR UPDATE + ACID tx"| PG
    UploadSvc -->|"RandomAccessFile seek(offset)"| Blobs
    BookmarkSvc -->|"owner_id scoped queries"| PG
    BookmarkSvc -->|"read verified audio"| Blobs
```

## Upload State Machine

```mermaid
stateDiagram-v2
    [*] --> INITIATED : POST /uploads/init (new clientEventId)
    INITIATED --> UPLOADING : PUT /uploads/{id}/chunks
    UPLOADING --> UPLOADING : PUT /chunks (next offset or retry)
    INITIATED --> INITIATED : POST /init retry (returns bytesReceived=0)
    UPLOADING --> UPLOADING : POST /init retry (returns bytesReceived)
    UPLOADING --> UPLOADING : POST /finalize when incomplete (422)
    UPLOADING --> COMPLETED : POST /finalize (size + SHA-256 match)
    INITIATED --> COMPLETED : POST /finalize (if single-chunk matches)
    COMPLETED --> COMPLETED : POST /finalize or /init retry (200 deduplicated)
```

## Database Schema (ERD)

Managed by Flyway (`src/main/resources/db/migration/V1__init_chronis_schema.sql`) with `spring.jpa.hibernate.ddl-auto=validate`.

```mermaid
erDiagram
    USERS ||--o{ DEVICES : owns
    USERS ||--o{ UPLOAD_SESSIONS : owns
    USERS ||--o{ BOOKMARKS : owns
    DEVICES ||--o{ UPLOAD_SESSIONS : initiates
    DEVICES ||--o{ BOOKMARKS : produces
    UPLOAD_SESSIONS ||--|| BOOKMARKS : promotes_to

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
```

An `event_audit_log` table also records lifecycle transitions (`UPLOAD_INITIATED`, `CHUNK_RECEIVED`, `UPLOAD_RESUMED`, `BOOKMARK_CREATED`, `DEVICE_REVOKED`, `BOOKMARK_ACCESS`) written in `REQUIRES_NEW` transactions so rejected attempts remain traceable.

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

    class AuthService {
        +authenticateUser(bearerHeader) UserEntity
        +authenticateDevice(deviceId, token, traceId) DeviceEntity
    }

    class UploadService {
        +initOrResumeUpload(device, req, traceId) UploadSessionResponse
        +uploadChunk(device, uploadId, offset, bytes, traceId) UploadSessionResponse
        +finalizeUpload(device, uploadId, traceId) BookmarkResponse
    }

    class BookmarkService {
        +listBookmarks(owner) List~BookmarkResponse~
        +getBookmark(owner, id, traceId) BookmarkResponse
        +getBookmarkPayload(owner, id, traceId) byte[]
        +updateVisibility(owner, id, visibility, traceId) BookmarkResponse
    }

    class BlobStorage {
        <<interface>>
        +writeChunk(key, offset, data) long
        +currentSize(key) long
        +sha256Hex(key) String
        +readAll(key) byte[]
    }

    class LocalFilesystemBlobStorage {
        -Path baseDir
    }

    PendantUploadController --> AuthService
    PendantUploadController --> UploadService
    OwnerBookmarkController --> AuthService
    OwnerBookmarkController --> BookmarkService
    UploadService --> BlobStorage
    BookmarkService --> BlobStorage
    BlobStorage <|.. LocalFilesystemBlobStorage
```

## Key Trade-Offs

| Decision | Chosen Approach | Alternative Considered | Why |
| :--- | :--- | :--- | :--- |
| Deduplication key | `(device_id, client_event_id)` composite unique key | Deduplicating by audio SHA-256 hash | Two distinct silent/short taps could theoretically hash similarly, whereas a per-press UUID scoped to `device_id` uniquely identifies the physical capture event without cross-device collision risks. |
| Concurrency control on finalize | Pessimistic row lock (`SELECT ... FOR UPDATE`) + DB `UNIQUE` constraint | Optimistic locking (`@Version`) | Duplicate retries on flaky links are expected, not exceptional. Row locking serializes concurrent finalize calls cleanly so the second caller gets a `200 OK` deduplicated response instead of a `409`/`500` optimistic lock failure. |
| Upload transport | API-mediated offset chunks (`X-Upload-Offset`) | Pre-signed S3 multipart URLs | Keeps offset validation, device revocation enforcement on every chunk, and SHA-256 verification inside one service boundary without requiring S3/MinIO to run tests locally. `BlobStorage` is behind an interface so object storage can swap in later. |
| Device credentials | Random 256-bit opaque token stored as SHA-256 hash | Short-lived JWTs | Low-power MCUs often lack reliable wall-clock sync after battery drain, causing spurious JWT `exp`/`nbf` failures. Opaque tokens + server-side `status = REVOKED` check allow instant revocation on lost hardware. |
| Integration test DB | Testcontainers `postgres:16-alpine` | In-memory H2 | H2 handles `FOR UPDATE` locking and `CHECK`/`UNIQUE` constraint violations differently from PostgreSQL. Running against real Postgres verifies the exact Flyway SQL used in production. |

## Endpoints

- `POST /api/v1/users` — create owner account, returns bearer token
- `POST /api/v1/devices` — pair pendant to authenticated owner, returns device token
- `GET /api/v1/devices` — list paired devices
- `POST /api/v1/devices/{deviceId}/revoke` — revoke device credentials immediately
- `POST /api/v1/uploads/init` — create or resume upload session (`X-Device-Id`, `X-Device-Token`)
- `PUT /api/v1/uploads/{uploadId}/chunks` — write binary slice at `X-Upload-Offset`
- `POST /api/v1/uploads/{uploadId}/finalize` — verify size + SHA-256 and publish bookmark
- `GET /api/v1/bookmarks` — list owner's bookmarks
- `GET /api/v1/bookmarks/{bookmarkId}` — read bookmark metadata (`403` if owned by another user)
- `GET /api/v1/bookmarks/{bookmarkId}/audio` — download raw audio bytes
- `PATCH /api/v1/bookmarks/{bookmarkId}/visibility` — toggle `PRIVATE` / `SHARED`
- `GET /api/v1/bookmarks/{bookmarkId}/trace` — inspect audit events for a bookmark
- `GET /api/v1/ml/synthetic-events?count=25&seed=42` — generate synthetic telemetry with zero user PII or private audio

Errors use RFC 7807 (`application/problem+json`) with `errorCode` and `traceId`.

## Running Locally

Run the integration test suite (requires Docker for Testcontainers):
```bash
./mvnw test
```

Start PostgreSQL + API via Docker Compose:
```bash
docker compose up --build -d
```

Simulate a mid-upload disconnect, resume, retry, and cross-account `403` check against a running local instance:
```bash
./scripts/demo_disconnect_recovery.sh
```
