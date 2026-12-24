-- Chronis Pendant Bookmark Service: Core Schema
-- Enforces source traceability (user -> device -> upload_session -> bookmark)
-- and database-level idempotency via UNIQUE (device_id, client_event_id).

CREATE TABLE users (
    id              UUID PRIMARY KEY,
    email           VARCHAR(255) NOT NULL UNIQUE,
    display_name    VARCHAR(120) NOT NULL,
    api_token_hash  VARCHAR(64)  NOT NULL UNIQUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE devices (
    id               UUID PRIMARY KEY,
    owner_id         UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    hardware_serial  VARCHAR(100) NOT NULL UNIQUE,
    firmware_version VARCHAR(50)  NOT NULL,
    token_hash       VARCHAR(64)  NOT NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    revoked_at       TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT chk_devices_status
        CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT chk_devices_revoked_at
        CHECK (
            (status = 'REVOKED' AND revoked_at IS NOT NULL)
            OR (status = 'ACTIVE' AND revoked_at IS NULL)
        )
);

CREATE INDEX idx_devices_owner_id ON devices (owner_id);

CREATE TABLE upload_sessions (
    id                 UUID PRIMARY KEY,
    device_id          UUID         NOT NULL REFERENCES devices (id) ON DELETE RESTRICT,
    owner_id           UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    client_event_id    UUID         NOT NULL,
    status             VARCHAR(20)  NOT NULL DEFAULT 'INITIATED',
    title              VARCHAR(200) NOT NULL,
    transcript_summary TEXT,
    content_type       VARCHAR(100) NOT NULL DEFAULT 'audio/ogg',
    expected_bytes     BIGINT       NOT NULL,
    bytes_received     BIGINT       NOT NULL DEFAULT 0,
    expected_sha256    VARCHAR(64)  NOT NULL,
    storage_key        VARCHAR(255) NOT NULL UNIQUE,
    duration_ms        INTEGER      NOT NULL,
    captured_at        TIMESTAMPTZ  NOT NULL,
    battery_percent    SMALLINT,
    firmware_version   VARCHAR(50),
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT uq_upload_sessions_device_event
        UNIQUE (device_id, client_event_id),
    CONSTRAINT chk_upload_sessions_status
        CHECK (status IN ('INITIATED', 'UPLOADING', 'COMPLETED', 'FAILED')),
    CONSTRAINT chk_upload_sessions_expected_bytes
        CHECK (expected_bytes > 0),
    CONSTRAINT chk_upload_sessions_bytes_received
        CHECK (bytes_received >= 0 AND bytes_received <= expected_bytes),
    CONSTRAINT chk_upload_sessions_duration_ms
        CHECK (duration_ms > 0),
    CONSTRAINT chk_upload_sessions_battery
        CHECK (battery_percent IS NULL OR (battery_percent >= 0 AND battery_percent <= 100))
);

CREATE INDEX idx_upload_sessions_owner_id ON upload_sessions (owner_id);

CREATE TABLE bookmarks (
    id                 UUID PRIMARY KEY,
    owner_id           UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    device_id          UUID         NOT NULL REFERENCES devices (id) ON DELETE RESTRICT,
    upload_session_id  UUID         NOT NULL UNIQUE REFERENCES upload_sessions (id) ON DELETE RESTRICT,
    client_event_id    UUID         NOT NULL,
    title              VARCHAR(200) NOT NULL,
    transcript_summary TEXT,
    audio_storage_key  VARCHAR(255) NOT NULL,
    audio_sha256       VARCHAR(64)  NOT NULL,
    audio_size_bytes   BIGINT       NOT NULL,
    duration_ms        INTEGER      NOT NULL,
    captured_at        TIMESTAMPTZ  NOT NULL,
    visibility         VARCHAR(20)  NOT NULL DEFAULT 'PRIVATE',
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT uq_bookmarks_device_event
        UNIQUE (device_id, client_event_id),
    CONSTRAINT chk_bookmarks_audio_size
        CHECK (audio_size_bytes > 0),
    CONSTRAINT chk_bookmarks_duration_ms
        CHECK (duration_ms > 0),
    CONSTRAINT chk_bookmarks_visibility
        CHECK (visibility IN ('PRIVATE', 'SHARED'))
);

CREATE INDEX idx_bookmarks_owner_captured ON bookmarks (owner_id, captured_at DESC);

CREATE TABLE event_audit_log (
    id              UUID PRIMARY KEY,
    trace_id        VARCHAR(64) NOT NULL,
    device_id       UUID,
    owner_id        UUID,
    client_event_id UUID,
    event_type      VARCHAR(60) NOT NULL,
    outcome         VARCHAR(30) NOT NULL,
    details         TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_event_audit_log_trace_id ON event_audit_log (trace_id);
CREATE INDEX idx_event_audit_log_device_event ON event_audit_log (device_id, client_event_id);
