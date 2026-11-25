// Phase 0 only: authenticated synthetic events, not the production bank ingestion API.
const json = (body, status = 200) => Response.json(body, { status, headers: { 'Cache-Control': 'no-store' } });
const idPattern = /^[A-Za-z0-9_-]{8,80}$/;
export async function hash(value) {
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value))), x => x.toString(16).padStart(2, '0')).join('');
}
export function validateEvent(input) {
  const fields = ['eventId', 'bankLabel', 'amountMinor', 'currency', 'scale', 'direction'];
  if (!input || Object.keys(input).some(k => !fields.includes(k)) || !fields.every(k => Object.hasOwn(input, k))) throw new Error('invalid_event');
  if (!idPattern.test(input.eventId) || typeof input.bankLabel !== 'string' || !input.bankLabel.startsWith('TEST ') || input.bankLabel.length > 60 || /[\x00-\x1f]|otp|verification|mã xác thực|mật khẩu/i.test(input.bankLabel)) throw new Error('invalid_event');
  if (typeof input.amountMinor !== 'string' || !/^[1-9][0-9]{0,15}$/.test(input.amountMinor) || BigInt(input.amountMinor) > 9000000000000000n) throw new Error('invalid_amount');
  if (!/^[A-Z]{3}$/.test(input.currency) || !Number.isInteger(input.scale) || input.scale < 0 || input.scale > 3 || (input.currency === 'VND' && input.scale !== 0) || !['credit', 'debit'].includes(input.direction)) throw new Error('invalid_event');
  return Object.fromEntries(fields.map(key => [key, input[key]]));
}
async function body(request, limit = 4096) {
  if (Number(request.headers.get('content-length')) > limit) throw new Error('body_too_large');
  const reader = request.body?.getReader();
  if (!reader) throw new Error('invalid_body');
  const chunks = []; let size = 0;
  while (true) {
    const { done, value } = await reader.read(); if (done) break;
    size += value.byteLength;
    if (size > limit) { await reader.cancel(); throw new Error('body_too_large'); }
    chunks.push(value);
  }
  const bytes = new Uint8Array(size); let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  return JSON.parse(new TextDecoder().decode(bytes));
}
function bearer(request) { return request.headers.get('Authorization')?.replace(/^Bearer /, '') || ''; }
async function isAdmin(request, env) {
  return Boolean(env.ADMIN_TOKEN && env.ADMIN_TOKEN.length >= 32 && bearer(request).length >= 32 && await hash(bearer(request)) === await hash(env.ADMIN_TOKEN));
}
async function device(request, env) {
  if (bearer(request).length < 32) return null;
  return env.DB.prepare('SELECT id, fcm_token FROM devices WHERE token_hash=? AND enabled=1').bind(await hash(bearer(request))).first();
}
const b64url = bytes => btoa(String.fromCharCode(...bytes)).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
const encode = object => b64url(new TextEncoder().encode(JSON.stringify(object)));
let cachedAccess;
async function accessToken(env) {
  if (cachedAccess?.until > Date.now()) return cachedAccess.value;
  const account = JSON.parse(env.FCM_SERVICE_ACCOUNT || '{}');
  if (!account.client_email || !account.private_key || !account.project_id) throw new Error('fcm_not_configured');
  const keyBytes = Uint8Array.from(atob(account.private_key.replace(/-----[^-]+-----|\s/g, '')), c => c.charCodeAt(0));
  const key = await crypto.subtle.importKey('pkcs8', keyBytes, { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign']);
  const now = Math.floor(Date.now() / 1000);
  const unsigned = encode({ alg: 'RS256', typ: 'JWT' }) + '.' + encode({ iss: account.client_email, scope: 'https://www.googleapis.com/auth/firebase.messaging', aud: 'https://oauth2.googleapis.com/token', iat: now, exp: now + 3600 });
  const signature = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(unsigned));
  const response = await fetch('https://oauth2.googleapis.com/token', { method: 'POST', body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion: unsigned + '.' + b64url(new Uint8Array(signature)) }), signal: AbortSignal.timeout(10000) });
  const result = await response.json();
  if (!response.ok || typeof result.access_token !== 'string') throw new Error('fcm_auth_failed');
  cachedAccess = { value: result.access_token, until: Date.now() + 3000000 };
  return result.access_token;
}
async function push(env, target, event, variant, priority) {
  if (!target.fcm_token) return 'no_token';
  const project = JSON.parse(env.FCM_SERVICE_ACCOUNT || '{}').project_id;
  if (!/^[a-z][a-z0-9-]{4,60}$/.test(project || '')) return 'not_configured';
  const data = variant === 'B' ? { kind: 'hint', eventId: event.eventId } : { kind: 'event', event: JSON.stringify(event) };
  const response = await fetch(`https://fcm.googleapis.com/v1/projects/${project}/messages:send`, {
    method: 'POST', headers: { Authorization: `Bearer ${await accessToken(env)}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ message: { token: target.fcm_token, data, android: { priority, ttl: '300s' } } }),
    signal: AbortSignal.timeout(10000),
  });
  return response.ok ? 'accepted' : `http_${response.status}`;
}
export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      if (url.pathname === '/health' && request.method === 'GET') return json({ prototype: true, configured: Boolean(env.ADMIN_TOKEN && env.FCM_SERVICE_ACCOUNT) });
      const admin = await isAdmin(request, env);
      if (url.pathname.startsWith('/v0/admin/') && !admin) return json({ error: 'unauthorized' }, 401);
      if (url.pathname === '/v0/admin/devices' && request.method === 'POST') {
        const value = await body(request);
        if (!idPattern.test(value.id || '') || typeof value.credential !== 'string' || value.credential.length < 32 || value.credential.length > 256) return json({ error: 'invalid_device' }, 400);
        const count = await env.DB.prepare('SELECT COUNT(*) AS n FROM devices').first();
        if (count.n >= 10) return json({ error: 'prototype_device_limit' }, 409);
        await env.DB.prepare('INSERT INTO devices(id,token_hash) VALUES (?,?)').bind(value.id, await hash(value.credential)).run();
        return json({ id: value.id }, 201);
      }
      if (url.pathname === '/v0/admin/events' && request.method === 'POST') {
        const value = await body(request);
        if (!['A', 'B'].includes(value.variant) || !['normal', 'high'].includes(value.priority)) return json({ error: 'invalid_delivery_option' }, 400);
        const core = validateEvent(value.event); const fingerprint = await hash(JSON.stringify(core));
        const event = { ...core, acceptedAt: Date.now(), replay: false };
        // Both the event and per-device pending records commit before push/network activity.
        await env.DB.batch([
          env.DB.prepare('INSERT INTO events(event_id,fingerprint,payload,accepted_at) VALUES (?,?,?,?) ON CONFLICT(event_id) DO NOTHING').bind(core.eventId, fingerprint, JSON.stringify(event), event.acceptedAt),
          env.DB.prepare('INSERT OR IGNORE INTO deliveries(event_id,device_id) SELECT ?,id FROM devices WHERE enabled=1').bind(core.eventId),
        ]);
        const stored = await env.DB.prepare('SELECT payload,fingerprint FROM events WHERE event_id=?').bind(core.eventId).first();
        if (stored.fingerprint !== fingerprint) return json({ error: 'event_id_conflict' }, 409);
        const targets = await env.DB.prepare('SELECT d.id,d.fcm_token FROM devices d JOIN deliveries x ON x.device_id=d.id WHERE x.event_id=? AND x.acknowledged_at IS NULL AND d.enabled=1').bind(core.eventId).all();
        const states = [];
        for (const target of targets.results) {
          const state = await push(env, target, JSON.parse(stored.payload), value.variant, value.priority).catch(() => 'send_failed');
          await env.DB.prepare('UPDATE deliveries SET push_state=? WHERE event_id=? AND device_id=?').bind(state, core.eventId, target.id).run();
          states.push({ deviceId: target.id, state });
        }
        return json({ eventId: core.eventId, stored: true, states });
      }
      const recipient = await device(request, env);
      if (!recipient) return json({ error: 'unauthorized' }, 401);
      if (url.pathname === '/v0/device/register' && request.method === 'POST') {
        const value = await body(request);
        if (typeof value.token !== 'string' || value.token.length < 20 || value.token.length > 4096) return json({ error: 'invalid_token' }, 400);
        await env.DB.prepare('UPDATE devices SET fcm_token=? WHERE id=?').bind(value.token, recipient.id).run();
        return json({ registered: true });
      }
      if (url.pathname === '/v0/device/ack' && request.method === 'POST') {
        const value = await body(request);
        if (!idPattern.test(value.eventId || '')) return json({ error: 'invalid_id' }, 400);
        const changed = await env.DB.prepare('UPDATE deliveries SET acknowledged_at=COALESCE(acknowledged_at,?) WHERE event_id=? AND device_id=?').bind(Date.now(), value.eventId, recipient.id).run();
        return changed.meta.changes ? json({ acknowledged: true }) : json({ error: 'not_found' }, 404);
      }
      if (url.pathname === '/v0/device/event' && request.method === 'GET') {
        const row = await env.DB.prepare('SELECT e.payload,x.acknowledged_at FROM events e JOIN deliveries x ON x.event_id=e.event_id WHERE e.event_id=? AND x.device_id=?').bind(url.searchParams.get('id'), recipient.id).first();
        if (!row) return json({ error: 'not_found' }, 404);
        return json({ ...JSON.parse(row.payload), replay: row.acknowledged_at !== null });
      }
      if (url.pathname === '/v0/device/replay' && request.method === 'GET') {
        const cursor = Number(url.searchParams.get('after') || '0');
        if (!Number.isSafeInteger(cursor) || cursor < 0) return json({ error: 'invalid_cursor' }, 400);
        const rows = await env.DB.prepare('SELECT e.sequence,e.payload FROM events e JOIN deliveries x ON x.event_id=e.event_id WHERE x.device_id=? AND e.sequence>? ORDER BY e.sequence LIMIT 25').bind(recipient.id, cursor).all();
        return json({ events: rows.results.map(r => ({ ...JSON.parse(r.payload), replay: true })), cursor: rows.results.at(-1)?.sequence || cursor });
      }
      return json({ error: 'not_found' }, 404);
    } catch (error) {
      const allowed = ['invalid_event', 'invalid_amount', 'body_too_large', 'invalid_body'];
      return json({ error: allowed.includes(error.message) ? error.message : 'request_failed' }, allowed.includes(error.message) || error instanceof SyntaxError ? 400 : 500);
    }
  },
};
