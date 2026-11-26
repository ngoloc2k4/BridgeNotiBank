import { hash, monthKey, monthRange, validateEvent } from './common.mjs';
import { upload, download } from './telegram.mjs';
const pageSize = 50;
const csv = value => '"' + String(value).replace(/^[\s]*[=+@-]/, "'$&").replaceAll('"', '""') + '"';
export function totals(events) {
  const result = {};
  for (const e of events) { const key = JSON.stringify([e.bankLabel, e.currency, e.scale, e.direction]); result[key] = (BigInt(result[key] || '0') + BigInt(e.amountMinor)).toString(); }
  return result;
}
export function renderPart(kind, month, rows) {
  const events = rows.map(r => ({ ...JSON.parse(r.payload), replay: true }));
  if (kind === 'json') return JSON.stringify({ format: 1, month, events });
  const fields = ['eventId','bankLabel','amountMinor','currency','scale','direction','acceptedAt'];
  return fields.join(',') + '\r\n' + events.map(e => fields.map(k => csv(e[k])).join(',')).join('\r\n') + '\r\n';
}
async function rowsFor(env, a, from, to) {
  const [start, end] = monthRange(a.month);
  return (await env.DB.prepare("SELECT sequence,payload FROM events WHERE accepted_at>=? AND accepted_at<? AND sequence>? AND sequence<=? AND restored=0 AND source_id NOT LIKE 'test:%' ORDER BY sequence LIMIT 50").bind(start, end, from, Math.min(to, a.watermark)).all()).results;
}
async function metadata(env, a) {
  const parts = (await env.DB.prepare('SELECT name,kind,from_sequence,to_sequence,sha256,byte_count,file_id,message_id FROM archive_parts WHERE month=? AND kind IN (\'json\',\'csv\') ORDER BY name').bind(a.month).all()).results;
  const stats = (await env.DB.prepare('SELECT totals,event_count FROM archive_totals WHERE month=?').bind(a.month).all()).results;
  const sums = {}; let count = 0;
  for (const stat of stats) { count += stat.event_count; for (const [key, amount] of Object.entries(JSON.parse(stat.totals))) sums[key] = (BigInt(sums[key] || '0') + BigInt(amount)).toString(); }
  if (count !== a.event_count || parts.some(p => !p.file_id)) throw new Error('archive_count_mismatch');
  const [start, end] = monthRange(a.month);
  const first = await env.DB.prepare("SELECT event_id FROM events WHERE accepted_at>=? AND accepted_at<? AND sequence<=? AND restored=0 AND source_id NOT LIKE 'test:%' ORDER BY sequence LIMIT 1").bind(start, end, a.watermark).first();
  const last = await env.DB.prepare("SELECT event_id FROM events WHERE accepted_at>=? AND accepted_at<? AND sequence<=? AND restored=0 AND source_id NOT LIKE 'test:%' ORDER BY sequence DESC LIMIT 1").bind(start, end, a.watermark).first();
  return { format: 1, archiveId: `${a.month}:${a.watermark}:1`, month: a.month, rangeUtcMs: [start, end], watermark: a.watermark, firstEventId: first?.event_id, lastEventId: last?.event_id, count, totalsMinorByCurrencyScaleDirection: sums, totalKeyFields: ['bankLabel','currency','scale','direction'], parts };
}
async function contentFor(env, a, part) {
  if (part.kind === 'json' || part.kind === 'csv') return renderPart(part.kind, a.month, await rowsFor(env, a, part.from_sequence, part.to_sequence));
  const manifest = await metadata(env, a);
  if (part.kind === 'report') return JSON.stringify({ format: 1, month: a.month, count: manifest.count, totalsMinorByCurrencyScaleDirection: manifest.totalsMinorByCurrencyScaleDirection }, null, 2);
  // Includes the verified report identity too, without a self-referential hash.
  const report = await env.DB.prepare("SELECT name,sha256,byte_count,file_id,message_id FROM archive_parts WHERE month=? AND kind='report' AND verified=1").bind(a.month).first();
  if (!report) throw new Error('report_not_verified');
  return JSON.stringify({ ...manifest, report }, null, 2);
}
async function addPart(env, a, name, kind, from, to, content) {
  const bytes = new TextEncoder().encode(content); if (bytes.length > 128 * 1024) throw new Error('archive_manifest_limit');
  await env.DB.prepare('INSERT OR IGNORE INTO archive_parts(month,name,kind,from_sequence,to_sequence,sha256,byte_count) VALUES (?,?,?,?,?,?,?)').bind(a.month, name, kind, from, to, await hash(bytes), bytes.length).run();
}
export async function cleanup(env, a, now) {
  if (a.state !== 'verified') return 0;
  const [start, end] = monthRange(a.month);
  const rows = (await env.DB.prepare("SELECT event_id FROM events WHERE accepted_at>=? AND accepted_at<? AND sequence<=? AND restored=0 AND source_id NOT LIKE 'test:%' AND NOT EXISTS (SELECT 1 FROM deliveries x WHERE x.event_id=events.event_id AND x.acknowledged_at IS NULL AND x.expires_at>?) ORDER BY sequence LIMIT 100").bind(start, end, a.watermark, now).all()).results;
  if (!rows.length) return 0;
  const marks = rows.map(() => '?').join(','); const ids = rows.map(r => r.event_id);
  await env.DB.batch([
    env.DB.prepare(`INSERT OR IGNORE INTO event_tombstones(event_id,fingerprint,source_id,expires_at) SELECT event_id,fingerprint,source_id,? FROM events WHERE event_id IN (${marks})`).bind(now + 60 * 86400000, ...ids),
    env.DB.prepare(`DELETE FROM deliveries WHERE event_id IN (${marks})`).bind(...ids),
    env.DB.prepare(`DELETE FROM relay WHERE event_id IN (${marks})`).bind(...ids),
    env.DB.prepare(`DELETE FROM events WHERE event_id IN (${marks})`).bind(...ids),
  ]);
  return rows.length;
}
/** One external file per tick; persisted progress survives failure/restarts. Never deletes on upload-only. */
export async function archiveTick(env, now = Date.now()) {
  if (env.TELEGRAM_DISABLED === 'true' || !env.TELEGRAM_BOT_TOKEN || !env.TELEGRAM_CHAT_ID) return { state: 'not_configured' };
  let a = await env.DB.prepare("SELECT * FROM archives WHERE state='building' ORDER BY month LIMIT 1").first();
  if (!a) {
    const row = await env.DB.prepare("SELECT accepted_at FROM events WHERE accepted_at<? AND restored=0 AND source_id NOT LIKE 'test:%' AND NOT EXISTS (SELECT 1 FROM archives a WHERE a.month=strftime('%Y-%m',datetime(events.accepted_at/1000,'unixepoch','+7 hours'))) ORDER BY accepted_at LIMIT 1").bind(monthRange(monthKey(now))[0]).first();
    if (row) {
      const month = monthKey(row.accepted_at); const [start, end] = monthRange(month);
      const snapshot = await env.DB.prepare("SELECT COUNT(*) AS n,COALESCE(MAX(sequence),0) AS watermark FROM events WHERE accepted_at>=? AND accepted_at<? AND restored=0 AND source_id NOT LIKE 'test:%'").bind(start, end).first();
      await env.DB.prepare('INSERT OR IGNORE INTO archives(month,watermark,event_count,created_at) VALUES (?,?,?,?)').bind(month, snapshot.watermark, snapshot.n, now).run();
      a = await env.DB.prepare('SELECT * FROM archives WHERE month=?').bind(month).first();
    } else {
      for (const verified of (await env.DB.prepare("SELECT * FROM archives WHERE state='verified' ORDER BY month LIMIT 12").all()).results) await cleanup(env, verified, now);
      return { state: 'idle' };
    }
  }
  const lease = now + 120000;
  const claimed = await env.DB.prepare("UPDATE archives SET lease_until=? WHERE month=? AND lease_until<=? AND state='building' RETURNING month").bind(lease, a.month, now).first();
  if (!claimed) return { state: 'busy' };
  try {
    let part = await env.DB.prepare('SELECT * FROM archive_parts WHERE month=? AND verified=0 ORDER BY name LIMIT 1').bind(a.month).first();
    if (!part) {
      const last = await env.DB.prepare("SELECT COALESCE(MAX(to_sequence),0) AS n FROM archive_parts WHERE month=? AND kind='json'").bind(a.month).first();
      const rows = await rowsFor(env, a, last.n, a.watermark);
      if (rows.length) {
        const to = rows.at(-1).sequence; const key = String(to).padStart(16, '0');
        const statements = [];
        for (const kind of ['json', 'csv']) {
          const content = renderPart(kind, a.month, rows);
          statements.push(env.DB.prepare('INSERT OR IGNORE INTO archive_parts(month,name,kind,from_sequence,to_sequence,sha256,byte_count) VALUES (?,?,?,?,?,?,?)').bind(a.month, `${a.month}-${key}.${kind}`, kind, last.n, to, await hash(content), new TextEncoder().encode(content).length));
        }
        statements.push(env.DB.prepare('INSERT OR IGNORE INTO archive_totals(month,part,totals,event_count) VALUES (?,?,?,?)').bind(a.month, key, JSON.stringify(totals(rows.map(r => JSON.parse(r.payload)))), rows.length));
        await env.DB.batch(statements);
      } else {
        const report = await env.DB.prepare("SELECT * FROM archive_parts WHERE month=? AND kind='report'").bind(a.month).first();
        if (!report) await addPart(env, a, `${a.month}-report.json`, 'report', 0, 0, await contentFor(env, a, { kind: 'report' }));
        else {
          const manifest = await env.DB.prepare("SELECT * FROM archive_parts WHERE month=? AND kind='manifest' AND verified=1").bind(a.month).first();
          if (manifest) {
            await env.DB.prepare("UPDATE archives SET state='verified' WHERE month=? AND lease_until=?").bind(a.month, lease).run();
            a.state = 'verified'; await cleanup(env, a, now); return { state: 'verified', month: a.month };
          }
          await addPart(env, a, `${a.month}-manifest.json`, 'manifest', 0, 0, await contentFor(env, a, { kind: 'manifest' }));
        }
      }
      part = await env.DB.prepare('SELECT * FROM archive_parts WHERE month=? AND verified=0 ORDER BY name LIMIT 1').bind(a.month).first();
    }
    const content = await contentFor(env, a, part);
    if (await hash(content) !== part.sha256) throw new Error('archive_source_changed');
    let fileId = part.file_id;
    if (!fileId) {
      const receipt = await upload(env, part.name, content); fileId = receipt.fileId;
      await env.DB.prepare('UPDATE archive_parts SET file_id=?,message_id=? WHERE month=? AND name=?').bind(fileId, receipt.messageId, a.month, part.name).run();
    }
    const bytes = await download(env, fileId);
    if (bytes.length !== part.byte_count || await hash(bytes) !== part.sha256) throw new Error('archive_hash_mismatch');
    await env.DB.prepare('UPDATE archive_parts SET verified=1 WHERE month=? AND name=? AND sha256=?').bind(a.month, part.name, part.sha256).run();
    return { state: 'part_verified', month: a.month, part: part.name };
  } finally { await env.DB.prepare('UPDATE archives SET lease_until=0 WHERE month=? AND lease_until=?').bind(a.month, lease).run(); }
}
/** Offline JSON part restore, admin only, no relay/delivery records or audio. Caller supplies verified hash. */
export async function restorePart(env, input) {
  if (typeof input.content !== 'string' || input.content.length > 30000 || await hash(input.content) !== input.sha256) throw new Error('restore_hash_mismatch');
  const file = JSON.parse(input.content); monthRange(file.month);
  if (file.format !== 1 || !Array.isArray(file.events) || file.events.length > pageSize) throw new Error('invalid_event');
  const statements = [];
  for (const e of file.events) {
    const { acceptedAt, replay, ...raw } = e; const core = validateEvent(raw);
    if (!Number.isSafeInteger(acceptedAt) || monthKey(acceptedAt) !== file.month || replay !== true) throw new Error('invalid_event');
    const fingerprint = await hash(JSON.stringify(core));
    const existing = await env.DB.prepare('SELECT fingerprint,accepted_at FROM events WHERE event_id=?').bind(core.eventId).first();
    if (existing && (existing.fingerprint !== fingerprint || existing.accepted_at !== acceptedAt)) throw new Error('restore_conflict');
    statements.push(env.DB.prepare("INSERT INTO events(event_id,fingerprint,payload,accepted_at,source_id,restored) VALUES (?,?,?,?,'restore',1) ON CONFLICT(event_id) DO NOTHING").bind(core.eventId, fingerprint, JSON.stringify({ ...core, acceptedAt, replay: true }), acceptedAt));
  }
  if (statements.length) await env.DB.batch(statements);
  return { restored: file.events.length, sideEffects: false };
}
