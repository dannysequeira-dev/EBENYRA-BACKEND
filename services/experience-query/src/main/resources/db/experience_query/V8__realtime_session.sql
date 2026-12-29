-- S35: temporary sandbox sessions for live connections (owner decision 2026-12-27). A session is not an identity and
-- grants nothing of its own: it narrows what the caller that opened it may already read, for a short time. Only digests
-- of the ticket and of the credential that opened it are kept. The future Identity service replaces this table.
CREATE TABLE realtime_session (
    id                uuid        PRIMARY KEY,
    tenant_id         uuid        NOT NULL,
    book_id           uuid        NOT NULL,
    caller            text        NOT NULL,
    credential_sha256 text        NOT NULL,
    ticket_sha256     text        NOT NULL UNIQUE,
    ticket_expires_at timestamptz NOT NULL,
    expires_at        timestamptz NOT NULL,
    redeemed_at       timestamptz,
    revoked_at        timestamptz
);
CREATE INDEX realtime_session_live ON realtime_session (tenant_id, book_id, caller, expires_at);

GRANT SELECT, INSERT, UPDATE, DELETE ON realtime_session TO experience_query_app;
GRANT SELECT ON realtime_session TO experience_query_backup, experience_query_ro;
