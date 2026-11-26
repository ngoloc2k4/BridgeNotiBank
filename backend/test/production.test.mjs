import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker, { cleanupTestEvents } from '../worker.mjs';
import { database } from './database.mjs';
import { ingest, retryPush } from '../delivery.mjs';
import { archiveTick, restorePart, renderPart, totals } from '../archive.mjs';
import { hash, monthKey, monthRange } from '../common.mjs';
const core = { eventId: 'event-live-12345', bankLabel: 'Demo bank', amountMinor: '150000', currency: 'VND', scale: 0, direction: 'credit' };
function fixture() {
  const env = { DB: database(), ADMIN_TOKEN: 'a'.repeat(40), ALLOW_TEST_API: 'true' };
  const call = (path, token = env.ADMIN_TOKEN, body) => worker.fetch(new Request('https://example.test' + path, { method: body ? 'POST' : 'GET', headers: { Authorization: 'Bearer ' + token }, body: body ? JSON.stringify(body) : undefined }), env);
  return { env, call };
}
test('scope, one-time pairing, pending approval, revoke and sender duplicate conflicts', async () => {
  const { env, call } = fixture();
  assert.equal((await call('/v1/admin/devices', undefined, { id: 'sender-one', credential: 's'.repeat(40), role: 'send' })).status, 201);
  const pair = await (await call('/v1/admin/pairs', undefined, {})).json();
  const request = { code: pair.code, id: 'receiver-one', credential: 'r'.repeat(40) };
  assert.equal((await call('/v1/pair/redeem', '', request)).status, 201);
  assert.equal((await call('/v1/pair/redeem', '', { ...request, id: 'receiver-two' })).status, 409);
  assert.equal((await call('/v1/device/history', 'r'.repeat(40))).status, 401);
  assert.equal((await call('/v1/admin/approve', undefined, { id: request.id })).status, 200);
  assert.equal((await call('/v1/sender/events', 'r'.repeat(40), core)).status, 403);
  assert.equal((await call('/v1/sender/events', 's'.repeat(40), core)).status, 200);
  assert.equal((await call('/v1/sender/events', 's'.repeat(40), core)).status, 200);
  assert.equal((await call('/v1/device/history', 's'.repeat(40))).status, 403);
  await call('/v1/admin/devices', undefined, { id: 'later-device', credential: 't'.repeat(40) });
  assert.equal((await call('/v1/sender/events', 's'.repeat(40), { ...core, amountMinor: '200000' })).status, 409);
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM deliveries').first()).n, 1);
  await call('/v1/admin/revoke', undefined, { id: request.id });
  assert.equal((await call('/v1/device/history', 'r'.repeat(40))).status, 401);
});
test('server sequence replay paginates across gaps, retry has deadline and backoff', async () => {
  const { env, call } = fixture();
  await call('/v1/admin/devices', undefined, { id: 'receiver-one', credential: 'r'.repeat(40) });
  for (let i = 0; i < 28; i++) await ingest(env, { ...core, eventId: 'test-event-' + i }, 'sender');
  const first = await (await call('/v0/device/replay?after=0', 'r'.repeat(40))).json();
  assert.equal(first.events.length, 25);
  const last = await (await call('/v0/device/replay?after=' + first.cursor, 'r'.repeat(40))).json();
  assert.equal(last.events.length, 3); assert.ok(last.events.every(e => e.replay));
  await retryPush(env, { limit: 1 });
  const row = await env.DB.prepare('SELECT * FROM deliveries WHERE attempts=1').first();
  assert.ok(row.next_at > Date.now()); assert.equal(row.lease_until, 0);
  assert.deepEqual(await retryPush(env, { now: Date.now() + 2 * 86400000 }), []);
});
test('archive verify failure preserves D1; resume verifies files, then deletes only old snapshot', async () => {
  const { env, call } = fixture();
  const now = Date.UTC(2026, 10, 5); const old = Date.UTC(2026, 9, 4);
  env.TELEGRAM_BOT_TOKEN = '12345678:' + 'b'.repeat(32); env.TELEGRAM_CHAT_ID = '-10012345';
  await ingest(env, core, 'sender', old);
  await ingest(env, { ...core, eventId: 'new-event-1234' }, 'sender', now);
  const original = globalThis.fetch; const files = new Map(); let corrupt = true; let uploads = 0;
  globalThis.fetch = async (url, options) => {
    if (url.endsWith('/sendDocument')) { uploads++; const doc = options.body.get('document'); const id = 'file' + uploads; files.set(id, new Uint8Array(await doc.arrayBuffer())); return Response.json({ ok: true, result: { message_id: uploads, document: { file_id: id } } }); }
    if (url.endsWith('/getFile')) { const id = JSON.parse(options.body).file_id; return Response.json({ ok: true, result: { file_path: 'documents/' + id, file_size: files.get(id).length } }); }
    if (url.includes('/file/bot')) { const id = url.split('/').at(-1); return new Response(corrupt ? 'corrupted' : files.get(id)); }
    throw new Error('unexpected_network');
  };
  try {
    await assert.rejects(archiveTick(env, now), /archive_hash_mismatch/);
    assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM events').first()).n, 2);
    corrupt = false;
    for (let i = 1; i < 10; i++) await archiveTick(env, now + i * 1000);
    assert.equal((await env.DB.prepare('SELECT state FROM archives').first()).state, 'verified');
    assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM events').first()).n, 1);
    assert.equal(await ingest(env, core, 'sender'), true);
    assert.equal(await ingest(env, { ...core, amountMinor: '300000' }, 'sender'), false);
    assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM events').first()).n, 1);
    assert.equal(uploads, 4); // CSV, JSON, report, manifest; corrupt download reuses file_id.
    const jsonPart = [...files.values()].map(b => new TextDecoder().decode(b)).find(s => { try { return Array.isArray(JSON.parse(s).events); } catch { return false; } });
    const restoredEnv = { DB: database() };
    await assert.rejects(restorePart(restoredEnv, { content: jsonPart, sha256: 'bad' }), /restore_hash_mismatch/);
    const result = await restorePart(restoredEnv, { content: jsonPart, sha256: await hash(jsonPart) });
    assert.equal(result.sideEffects, false);
    assert.equal((await restoredEnv.DB.prepare('SELECT COUNT(*) AS n FROM deliveries').first()).n, 0);
    assert.equal((await restoredEnv.DB.prepare('SELECT COUNT(*) AS n FROM relay').first()).n, 0);
    assert.equal((await restoredEnv.DB.prepare('SELECT COUNT(*) AS n FROM events').first()).n, 1);
  } finally { globalThis.fetch = original; }
});
test('VN month boundary, expired pairing, raw and mixed verification rejection', async () => {
  assert.equal(monthKey(Date.UTC(2026, 9, 31, 17)), '2026-11');
  assert.equal(monthRange('2026-11')[0], Date.UTC(2026, 9, 31, 17));
  const { env, call } = fixture();
  const code = 'f'.repeat(32);
  await env.DB.prepare('INSERT INTO pair_codes(code_hash,expires_at) VALUES (?,?)').bind(await hash(code), 1).run();
  assert.equal((await call('/v1/pair/redeem', '', { code, id: 'receiver-expired', credential: 'x'.repeat(40) })).status, 409);
  await assert.rejects(ingest(env, { ...core, bankLabel: 'Mã xác thực' }, 'sender'));
  await assert.rejects(ingest(env, { ...core, raw: 'notification' }, 'sender'));
});

test('archive CSV neutralizes spreadsheet formulas and does not mix bank totals', () => {
  const rows = [{ payload: JSON.stringify({ eventId: 'event-12345678', bankLabel: '=cmd|hello', amountMinor: '100', currency: 'VND', scale: 0, direction: 'credit', acceptedAt: 1 }) }];
  const text = renderPart('csv', '2026-11', rows);
  assert.match(text, /"'=cmd\|hello"/);
  const sums = totals([
    { bankLabel: 'Bank A', currency: 'VND', scale: 0, direction: 'credit', amountMinor: '100' },
    { bankLabel: 'Bank B', currency: 'VND', scale: 0, direction: 'credit', amountMinor: '200' },
  ]);
  assert.equal(Object.keys(sums).length, 2);
});

test('TEST-only events expire outside archives and leave a bounded tombstone', async () => {
  const env = { DB: database() }; const now = Date.now();
  await ingest(env, { ...core, eventId: 'test-event-fake-1', bankLabel: 'TEST bank' }, 'test:admin', now - 2 * 86400000);
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM events').first()).n, 1);
  await cleanupTestEvents(env, now);
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM events').first()).n, 0);
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM event_tombstones').first()).n, 1);
  assert.equal(await ingest(env, { ...core, eventId: 'test-event-fake-1', bankLabel: 'TEST bank' }, 'test:admin', now), true);
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM events').first()).n, 0);
});


test('archive ignores restored records and synthetic events in the same month', async () => {
  const { env } = fixture(); const now = Date.UTC(2026, 10, 5); const old = Date.UTC(2026, 9, 4);
  env.TELEGRAM_BOT_TOKEN = '12345678:' + 'b'.repeat(32); env.TELEGRAM_CHAT_ID = '-10012345';
  await ingest(env, core, 'sender', old);
  await ingest(env, { ...core, eventId: 'test-mixed-archive', bankLabel: 'TEST bank' }, 'test:admin', old);
  const restored = { ...core, eventId: 'restored-mixed-1234', acceptedAt: old, replay: true };
  const content = JSON.stringify({ format: 1, month: monthKey(old), events: [restored] });
  await restorePart(env, { content, sha256: await hash(content) });
  const original = globalThis.fetch; const files = new Map(); let uploads = 0;
  globalThis.fetch = async (url, options) => {
    if (url.endsWith('/sendDocument')) { const id = 'file' + ++uploads; files.set(id, new Uint8Array(await options.body.get('document').arrayBuffer())); return Response.json({ ok: true, result: { message_id: uploads, document: { file_id: id } } }); }
    if (url.endsWith('/getFile')) { const id = JSON.parse(options.body).file_id; return Response.json({ ok: true, result: { file_path: 'documents/' + id, file_size: files.get(id).length } }); }
    if (url.includes('/file/bot')) return new Response(files.get(url.split('/').at(-1)));
    throw new Error('unexpected_network');
  };
  try {
    for (let i = 0; i < 8; i++) await archiveTick(env, now + i * 1000);
    const archive = await env.DB.prepare('SELECT * FROM archives').first();
    assert.equal(archive.state, 'verified'); assert.equal(archive.event_count, 1);
    const exported = [...files.values()].map(bytes => { try { return JSON.parse(new TextDecoder().decode(bytes)); } catch { return {}; } }).filter(file => Array.isArray(file.events));
    assert.deepEqual(exported.flatMap(file => file.events.map(event => event.eventId)), [core.eventId]);
    const remaining = (await env.DB.prepare('SELECT event_id FROM events ORDER BY event_id').all()).results.map(row => row.event_id);
    assert.deepEqual(remaining, ['restored-mixed-1234', 'test-mixed-archive']);
  } finally { globalThis.fetch = original; }
});
