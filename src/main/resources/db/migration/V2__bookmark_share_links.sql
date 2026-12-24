-- Scoped, time-bounded, revocable share tokens for individual bookmarks

CREATE TABLE bookmark_shares (
    id          UUID PRIMARY KEY,
    bookmark_id UUID        NOT NULL REFERENCES bookmarks (id) ON DELETE CASCADE,
    owner_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash  VARCHAR(64) NOT NULL UNIQUE,
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT chk_bookmark_shares_expiry
        CHECK (expires_at > created_at)
);

CREATE INDEX idx_bookmark_shares_bookmark_id ON bookmark_shares (bookmark_id);
