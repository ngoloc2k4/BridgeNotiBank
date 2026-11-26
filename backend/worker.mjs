import { json, idPattern, hash, body, bearer, validCredential, rate, validateEvent } from './common.mjs';
import { ingest, retryPush } from './delivery.mjs';
import { archiveTick, restorePart } from './archive.mjs';
import { relayTick } from './telegram.mjs';
export { hash, validateEvent } from './common.mjs';
async function isAdmin(request, env) { return validCredential(env.ADMIN_TOKEN) && validCredential(bearer(request)) && await hash(bearer(request)) === await hash(env.ADMIN_TOKEN); }
async function device(request, env) {
  if (!validCredential(bearer(request))) return null;
  return env.DB.prepare('SELECT id,role,fcm_token FROM devices WHERE token_hash=? AND enabled=1').bind(await hash(bearer(request))).first();
}
const cursorValue = url => { const n = Number(url.searchParams.get('after') || '0'); if (!Number.isSafeInteger(n) || n < 0) throw new Error('invalid_cursor'); return n; };
export async function cleanupTestEvents(env, now = Date.now()) {
  const rows = (await env.DB.prepare("SELECT e.event_id,e.fingerprint,e.source_id FROM events e WHERE e.source_id LIKE 'test:%' AND e.accepted_at<=? AND NOT EXISTS (SELECT 1 FROM deliveries x WHERE x.event_id=e.event_id AND x.acknowledged_at IS NULL AND x.expires_at>?) LIMIT 100").bind(now - 86400000, now).all()).results;
  if (!rows.length) return;
  const statements = [];
  for (const row of rows) statements.push(
    env.DB.prepare('INSERT OR IGNORE INTO event_tombstones(event_id,fingerprint,source_id,expires_at) VALUES (?,?,?,?)').bind(row.event_id,row.fingerprint,row.source_id,now+60*86400000),
    env.DB.prepare('DELETE FROM deliveries WHERE event_id=?').bind(row.event_id),
    env.DB.prepare('DELETE FROM relay WHERE event_id=?').bind(row.event_id),
    env.DB.prepare('DELETE FROM events WHERE event_id=?').bind(row.event_id),
  );
  await env.DB.batch(statements);
}
export default {
  async scheduled(event, env, ctx) {
    const run = async () => {
      await cleanupTestEvents(env); await retryPush(env); await relayTick(env).catch(() => {}); await archiveTick(env).catch(() => {});
      await env.DB.prepare('DELETE FROM rate_limits WHERE expires_at<?').bind(Date.now()).run();
      await env.DB.prepare('DELETE FROM event_tombstones WHERE expires_at<?').bind(Date.now()).run();
      await env.DB.prepare('DELETE FROM pair_codes WHERE expires_at<?').bind(Date.now()).run();
    };
    ctx.waitUntil(run());
  },
  async fetch(request, env, ctx) {
    try {
      const url = new URL(request.url); const path = url.pathname; const post = request.method === 'POST';
      if (path === '/health') return json({ version: 1, configured: Boolean(env.ADMIN_TOKEN && env.FCM_SERVICE_ACCOUNT), archiveConfigured: Boolean(env.TELEGRAM_DISABLED !== 'true' && env.TELEGRAM_BOT_TOKEN && env.TELEGRAM_CHAT_ID) });
      const adminPath = /^\/v[01]\/admin\//.test(path);
      const admin = adminPath && await isAdmin(request, env);
      if (adminPath && !admin) return json({ error: 'unauthorized' }, 401);
      if (path === '/v1/pair/redeem' && post) {
        if (!await rate(env, 'pair:' + (request.headers.get('CF-Connecting-IP') || 'unknown'), 10)) return json({ error: 'rate_limited' }, 429);
        const v = await body(request);
        if (!idPattern.test(v.id || '') || !validCredential(v.credential) || !/^[a-f0-9]{32}$/.test(v.code || '')) return json({ error: 'invalid_pair' }, 400);
        const code = await hash(v.code); const now = Date.now();
        await env.DB.batch([
          env.DB.prepare("INSERT INTO devices(id,token_hash,role,enabled,created_at) SELECT ?,?,'receive',0,? FROM pair_codes WHERE code_hash=? AND used_by IS NULL AND expires_at>? AND (SELECT COUNT(*) FROM devices)<10").bind(v.id, await hash(v.credential), now, code, now),
          env.DB.prepare('UPDATE pair_codes SET used_by=? WHERE code_hash=? AND used_by IS NULL AND EXISTS (SELECT 1 FROM devices WHERE id=? AND created_at=?)').bind(v.id, code, v.id, now),
        ]);
        const pair = await env.DB.prepare('SELECT used_by FROM pair_codes WHERE code_hash=?').bind(code).first();
        return pair?.used_by === v.id ? json({ state: 'pending_approval', deviceId: v.id }, 201) : json({ error: 'invalid_or_expired_pair' }, 409);
      }
      if (admin) {
        if ((path === '/v0/admin/devices' || path === '/v1/admin/devices') && post) {
          const v = await body(request); const role = v.role || 'receive';
          if (!idPattern.test(v.id || '') || !validCredential(v.credential) || !['send','receive'].includes(role)) return json({ error: 'invalid_device' }, 400);
          const inserted = await env.DB.prepare('INSERT INTO devices(id,token_hash,role,created_at) SELECT ?,?,?,? WHERE (SELECT COUNT(*) FROM devices)<10 RETURNING id').bind(v.id, await hash(v.credential), role, Date.now()).first();
          return inserted ? json({ id: v.id, role }, 201) : json({ error: 'device_limit' }, 409);
        }
        if (path === '/v1/admin/devices' && request.method === 'GET') return json({ devices: (await env.DB.prepare('SELECT id,role,enabled,created_at FROM devices ORDER BY created_at LIMIT 10').all()).results });
        if (path === '/v1/admin/pairs' && post) {
          const code = crypto.randomUUID().replaceAll('-', '');
          await env.DB.prepare('INSERT INTO pair_codes(code_hash,expires_at) VALUES (?,?)').bind(await hash(code), Date.now() + 600000).run();
          return json({ code, expiresInSeconds: 600 }, 201);
        }
        if ((path === '/v1/admin/approve' || path === '/v1/admin/revoke') && post) {
          const v = await body(request); if (!idPattern.test(v.id || '')) throw new Error('invalid_event');
          const result = await env.DB.prepare('UPDATE devices SET enabled=?,fcm_token=NULL WHERE id=?').bind(path.endsWith('approve') ? 1 : 0, v.id).run();
          return json({ changed: result.meta.changes > 0 });
        }
        if (path === '/v0/admin/events' && post) {
          const v = await body(request); if (env.ALLOW_TEST_API !== 'true' || !['A','B'].includes(v.variant) || !['normal','high'].includes(v.priority) || !v.event?.bankLabel?.startsWith('TEST ')) throw new Error('invalid_event');
          if (!await ingest(env, v.event, 'test:admin')) return json({ error: 'event_id_conflict' }, 409);
          return json({ eventId: v.event.eventId, stored: true, states: await retryPush(env, { eventId: v.event.eventId, variant: v.variant, priority: v.priority, limit: 10 }) });
        }
        if (path === '/v1/admin/status' && request.method === 'GET') {
          return json({ archives: (await env.DB.prepare('SELECT month,event_count,state FROM archives ORDER BY month DESC LIMIT 12').all()).results,
            pending: await env.DB.prepare('SELECT COUNT(*) AS count FROM deliveries WHERE acknowledged_at IS NULL AND expires_at>?').bind(Date.now()).first(),
            relay: (await env.DB.prepare('SELECT state,COUNT(*) AS count FROM relay GROUP BY state').all()).results });
        }
        if (path === '/v1/admin/archive/tick' && post) return json(await archiveTick(env));
        if (path === '/v1/admin/restore' && post) return json(await restorePart(env, await body(request, 32768)));
        return json({ error: 'not_found' }, 404);
      }
      const recipient = await device(request, env); if (!recipient) return json({ error: 'unauthorized' }, 401);
      if (!await rate(env, 'device:' + recipient.id, 120)) return json({ error: 'rate_limited' }, 429);
      if (path === '/v1/sender/events' && post) {
        if (recipient.role !== 'send') return json({ error: 'forbidden' }, 403);
        const v = await body(request); const stored = await ingest(env, v, recipient.id);
        if (stored && ctx) ctx.waitUntil(Promise.allSettled([retryPush(env, { eventId: v.eventId, limit: 10 }), relayTick(env)]));
        return stored ? json({ eventId: v.eventId, stored: true }) : json({ error: 'event_id_conflict' }, 409);
      }
      if (recipient.role !== 'receive') return json({ error: 'forbidden' }, 403);
      if (path === '/v0/device/register' && post) {
        const v = await body(request); if (typeof v.token !== 'string' || v.token.length < 20 || v.token.length > 4096) throw new Error('invalid_event');
        await env.DB.prepare('UPDATE devices SET fcm_token=? WHERE id=?').bind(v.token, recipient.id).run(); return json({ registered: true });
      }
      if (path === '/v0/device/ack' && post) {
        const v = await body(request); if (!idPattern.test(v.eventId || '')) throw new Error('invalid_event');
        const result = await env.DB.prepare('UPDATE deliveries SET acknowledged_at=COALESCE(acknowledged_at,?) WHERE event_id=? AND device_id=?').bind(Date.now(), v.eventId, recipient.id).run();
        return result.meta.changes ? json({ acknowledged: true }) : json({ error: 'not_found' }, 404);
      }
      if (path === '/v0/device/event' && request.method === 'GET') {
        const row = await env.DB.prepare('SELECT e.payload,x.acknowledged_at FROM events e JOIN deliveries x ON x.event_id=e.event_id WHERE e.event_id=? AND x.device_id=?').bind(url.searchParams.get('id'), recipient.id).first();
        return row ? json({ ...JSON.parse(row.payload), replay: row.acknowledged_at !== null }) : json({ error: 'not_found' }, 404);
      }
      if ((path === '/v0/device/replay' || path === '/v1/device/history') && request.method === 'GET') {
        const cursor = cursorValue(url);
        const rows = await env.DB.prepare('SELECT e.sequence,e.payload FROM events e JOIN deliveries x ON x.event_id=e.event_id WHERE x.device_id=? AND e.sequence>? ORDER BY e.sequence LIMIT 25').bind(recipient.id, cursor).all();
        return json({ events: rows.results.map(r => ({ ...JSON.parse(r.payload), replay: true })), cursor: rows.results.at(-1)?.sequence || cursor });
      }
      return json({ error: 'not_found' }, 404);
    } catch (error) {
      const known = ['invalid_event','invalid_amount','invalid_body','invalid_cursor','body_too_large','invalid_month','restore_hash_mismatch','restore_conflict'];
      return json({ error: known.includes(error.message) ? error.message : 'request_failed' }, known.includes(error.message) || error instanceof SyntaxError ? 400 : 500);
    }
  },
};
