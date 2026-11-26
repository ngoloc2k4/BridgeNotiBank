-- BridgeNotiBank — Production D1 Schema Migration (v2.0)
-- Tickets 16 & 17: Telegram Routing & Monthly Archive State Machine

-- 1. Telegram Configuration
CREATE TABLE IF NOT EXISTS telegram_config (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    bot_token TEXT NOT NULL,
    target_user_id TEXT NOT NULL,
    group_id TEXT,
    topic_id TEXT,
    enabled INTEGER NOT NULL DEFAULT 1,
    updated_at INTEGER NOT NULL
);

-- 2. Monthly Archive Snapshots & State Machine
-- Status: PREPARED -> UPLOADING -> VERIFYING -> VERIFIED -> CLEANUP_PENDING -> CLEANED
CREATE TABLE IF NOT EXISTS monthly_archives (
    archive_id TEXT PRIMARY KEY,
    year_month TEXT NOT NULL UNIQUE,
    status TEXT NOT NULL DEFAULT 'PREPARED' CHECK (status IN ('PREPARED', 'UPLOADING', 'VERIFYING', 'VERIFIED', 'CLEANUP_PENDING', 'CLEANED')),
    event_count INTEGER NOT NULL,
    total_amount_minor INTEGER NOT NULL,
    start_time_ms INTEGER NOT NULL,
    end_time_ms INTEGER NOT NULL,
    json_sha256 TEXT NOT NULL,
    csv_sha256 TEXT NOT NULL,
    telegram_file_id TEXT,
    prepared_at INTEGER NOT NULL,
    verified_at INTEGER,
    cleaned_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_monthly_archives_status ON monthly_archives (status, year_month);
