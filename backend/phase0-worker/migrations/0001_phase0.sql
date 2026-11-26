-- Phase 0 synthetic probe schema for Cloudflare D1
CREATE TABLE IF NOT EXISTS phase0_events (
  server_sequence INTEGER PRIMARY KEY AUTOINCREMENT,
  event_id TEXT NOT NULL UNIQUE,
  variant TEXT NOT NULL CHECK (variant IN ('A', 'B')),
  bank_label TEXT NOT NULL,
  direction TEXT NOT NULL CHECK (direction = 'credit'),
  amount_minor TEXT NOT NULL,
  currency TEXT NOT NULL DEFAULT 'VND',
  scale INTEGER NOT NULL DEFAULT 0,
  account_masked TEXT NOT NULL,
  observed_at INTEGER NOT NULL,
  server_accepted_at INTEGER NOT NULL,
  fcm_dispatched INTEGER NOT NULL DEFAULT 0,
  fcm_status INTEGER
);

CREATE INDEX IF NOT EXISTS idx_phase0_events_variant
  ON phase0_events (variant, server_sequence);

CREATE TABLE IF NOT EXISTS phase0_acks (
  device_id TEXT NOT NULL,
  event_id TEXT NOT NULL,
  variant TEXT NOT NULL CHECK (variant IN ('A', 'B')),
  fcm_received_at INTEGER,
  db_persisted_at INTEGER,
  popup_shown_at INTEGER,
  ack_sent_at INTEGER NOT NULL,
  recorded_at INTEGER NOT NULL,
  PRIMARY KEY (device_id, event_id),
  FOREIGN KEY (event_id) REFERENCES phase0_events(event_id)
);

CREATE INDEX IF NOT EXISTS idx_phase0_acks_variant
  ON phase0_acks (variant, event_id);
