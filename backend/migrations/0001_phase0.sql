CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  token_hash TEXT UNIQUE NOT NULL,
  fcm_token TEXT,
  enabled INTEGER NOT NULL DEFAULT 1
);
CREATE TABLE IF NOT EXISTS events (
  sequence INTEGER PRIMARY KEY AUTOINCREMENT,
  event_id TEXT UNIQUE NOT NULL,
  fingerprint TEXT NOT NULL,
  payload TEXT NOT NULL,
  accepted_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS deliveries (
  event_id TEXT NOT NULL REFERENCES events(event_id),
  device_id TEXT NOT NULL REFERENCES devices(id),
  acknowledged_at INTEGER,
  push_state TEXT NOT NULL DEFAULT 'pending',
  PRIMARY KEY (event_id, device_id)
);
CREATE INDEX IF NOT EXISTS delivery_device ON deliveries(device_id, acknowledged_at);
