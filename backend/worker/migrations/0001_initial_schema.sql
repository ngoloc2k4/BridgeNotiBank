-- BridgeNotiBank — Production D1 Initial Schema (v1.0)
-- Tickets 11, 12, 13: Single-Owner Bootstrap, Device Pairing, Idempotent Events, Cursor Sync, Device ACKs

-- 1. Owner Devices (Bootstrap via OWNER_ADMIN_SECRET)
CREATE TABLE IF NOT EXISTS owner_devices (
    device_id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    credential_hash TEXT NOT NULL UNIQUE,
    created_at INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL,
    revoked_at INTEGER
);

-- 2. Paired Devices (Receiver & POS)
CREATE TABLE IF NOT EXISTS paired_devices (
    device_id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('RECEIVER', 'POS')),
    credential_hash TEXT NOT NULL UNIQUE,
    fcm_token TEXT,
    paired_at INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL,
    last_sync_seq INTEGER NOT NULL DEFAULT 0,
    revoked_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_paired_devices_role ON paired_devices (role, revoked_at);

-- 3. Pairing Codes (10-minute short-lived one-time pairing protocol)
CREATE TABLE IF NOT EXISTS pairing_codes (
    code TEXT PRIMARY KEY,
    created_by TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'REQUESTED', 'APPROVED', 'USED', 'EXPIRED')),
    requested_device_id TEXT,
    requested_name TEXT,
    requested_role TEXT CHECK (requested_role IN ('RECEIVER', 'POS')),
    requested_at INTEGER,
    issued_credential_hash TEXT,
    one_time_token TEXT,
    approved_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_pairing_codes_status ON pairing_codes (status, expires_at);

-- 4. Ingested Transaction Events (Monotonic server_sequence, Draft v1 schema)
CREATE TABLE IF NOT EXISTS events (
    event_id TEXT PRIMARY KEY,
    sender_id TEXT NOT NULL,
    server_sequence INTEGER NOT NULL UNIQUE,
    source_package TEXT NOT NULL,
    bank_label TEXT NOT NULL,
    direction TEXT NOT NULL CHECK (direction = 'credit'),
    amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
    currency TEXT NOT NULL DEFAULT 'VND',
    scale INTEGER NOT NULL DEFAULT 0,
    account_masked TEXT NOT NULL,
    memo TEXT,
    observed_at INTEGER NOT NULL,
    occurred_at INTEGER,
    accepted_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_events_sequence ON events (server_sequence ASC);
CREATE INDEX IF NOT EXISTS idx_events_accepted ON events (accepted_at ASC);

-- 5. Device Acknowledgements (Per-device telemetry)
CREATE TABLE IF NOT EXISTS device_acks (
    device_id TEXT NOT NULL,
    event_id TEXT NOT NULL,
    server_sequence INTEGER NOT NULL,
    fcm_received_at INTEGER,
    db_persisted_at INTEGER,
    popup_shown_at INTEGER,
    ack_sent_at INTEGER,
    recorded_at INTEGER NOT NULL,
    PRIMARY KEY (device_id, event_id)
);
CREATE INDEX IF NOT EXISTS idx_device_acks_seq ON device_acks (device_id, server_sequence);

-- 6. Monotonic Sequence Watermark
CREATE TABLE IF NOT EXISTS sequence_watermark (
    name TEXT PRIMARY KEY,
    last_sequence INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO sequence_watermark (name, last_sequence, updated_at) VALUES ('events', 0, 0);
