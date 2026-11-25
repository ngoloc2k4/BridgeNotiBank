import { hash, validateEvent } from './common.mjs';
import { push } from './push.mjs';
export async function ingest(env, input, sourceId, now = null) {
  const core = validateEvent(input); const fingerprint = await hash(JSON.stringify(core));
  const tombstone = await env.DB.prepare('SELECT fingerprint,source_id FROM event_tombstones WHERE event_id=?').bind(core.eventId).first();
  if (tombstone) return tombstone.fingerprint === fingerprint && tombstone.source_id === sourceId;
  const event = { ...core, acceptedAt: 1, replay: false };
  const dbNow = "COALESCE(?,CAST((julianday('now')-2440587.5)*86400000 AS INTEGER))";
  // A conflicting ID cannot create deliveries. Batch is atomic, including sender scope checks.
  await env.DB.batch([
    env.DB.prepare(`INSERT INTO events(event_id,fingerprint,payload,accepted_at,source_id) VALUES (?,?,json_set(?,'$.acceptedAt',${dbNow}),${dbNow},?) ON CONFLICT(event_id) DO NOTHING`).bind(core.eventId, fingerprint, JSON.stringify(event), now, now, sourceId),
    env.DB.prepare("INSERT OR IGNORE INTO deliveries(event_id,device_id,expires_at) SELECT e.event_id,d.id,e.accepted_at+86400000 FROM events e CROSS JOIN devices d WHERE e.event_id=? AND e.fingerprint=? AND e.source_id=? AND e.restored=0 AND d.enabled=1 AND d.role='receive'").bind(core.eventId, fingerprint, sourceId),
    env.DB.prepare("INSERT OR IGNORE INTO relay(event_id) SELECT event_id FROM events WHERE event_id=? AND fingerprint=? AND source_id=? AND restored=0").bind(core.eventId, fingerprint, sourceId),
  ]);
  const stored = await env.DB.prepare('SELECT fingerprint,source_id FROM events WHERE event_id=?').bind(core.eventId).first();
  return stored.fingerprint === fingerprint && stored.source_id === sourceId;
}
export async function retryPush(env, options = {}) {
  const now = options.now || Date.now(); const limit = Math.min(options.limit || 3, 10);
  const targets = await env.DB.prepare("SELECT x.event_id,x.device_id,x.attempts,d.fcm_token,e.payload FROM deliveries x JOIN devices d ON d.id=x.device_id JOIN events e ON e.event_id=x.event_id WHERE x.acknowledged_at IS NULL AND x.next_at<=? AND x.lease_until<=? AND x.attempts<12 AND x.expires_at>? AND d.enabled=1 AND (? IS NULL OR x.event_id=?) ORDER BY x.next_at LIMIT ?").bind(now, now, now, options.eventId || null, options.eventId || null, limit).all();
  const states = [];
  for (const row of targets.results) {
    const lease = now + 60000;
    const claim = await env.DB.prepare('UPDATE deliveries SET lease_until=? WHERE event_id=? AND device_id=? AND lease_until<=? AND acknowledged_at IS NULL RETURNING event_id').bind(lease, row.event_id, row.device_id, now).first();
    if (!claim) continue;
    const state = await push(env, row, JSON.parse(row.payload), options.variant || env.PUSH_VARIANT || 'B', options.priority || env.PUSH_PRIORITY || 'high').catch(() => 'send_failed');
    await env.DB.prepare('UPDATE deliveries SET push_state=?,attempts=attempts+1,next_at=?,lease_until=0 WHERE event_id=? AND device_id=? AND lease_until=?').bind(state, now + Math.min(3600000, 30000 * 2 ** row.attempts), row.event_id, row.device_id, lease).run();
    states.push({ deviceId: row.device_id, state });
  }
  return states;
}
