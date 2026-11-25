import { test } from 'node:test';
import assert from 'node:assert/strict';
import { DatabaseSync } from 'node:sqlite';
import { readFileSync } from 'node:fs';
import worker, { hash, validateEvent } from '../worker.mjs';
const core = { eventId: 'test-event-1234', bankLabel: 'TEST bank', amountMinor: '150000', currency: 'VND', scale: 0, direction: 'credit' };
function database() {
  const db = new DatabaseSync(':memory:'); db.exec(readFileSync(new URL('../migrations/0001_phase0.sql', import.meta.url), 'utf8'));
  const prepare = sql => {
    let params = [];
    const query = { bind(...p) { params = p; return query; }, async first() { return db.prepare(sql).get(...params) || null; }, async all() { return { results: db.prepare(sql).all(...params) }; }, async run() { return { meta: db.prepare(sql).run(...params) }; } };
    return query;
  };
  return { prepare, async batch(statements) { db.exec('BEGIN'); try { const result = []; for (const s of statements) result.push(await s.run()); db.exec('COMMIT'); return result; } catch (e) { db.exec('ROLLBACK'); throw e; } } };
}
test('schema refuses raw content, OTP, ambiguous or overflowing money', () => {
  assert.deepEqual(validateEvent(core), core);
  for (const value of [{ ...core, memo: 'secret' }, { ...core, bankLabel: 'TEST OTP' }, { ...core, scale: 2 }, { ...core, amountMinor: '9000000000000001' }, { ...core, direction: 'unknown' }]) assert.throws(() => validateEvent(value));
});
test('authenticated delivery is idempotent, isolated and replay does not advance across pages', async () => {
  const env = { DB: database(), ADMIN_TOKEN: 'a'.repeat(40) };
  const call = (path, token, method = 'GET', body) => worker.fetch(new Request('https://example.test' + path, { method, headers: { Authorization: 'Bearer ' + token }, body: body ? JSON.stringify(body) : undefined }), env);
  assert.equal((await call('/v0/admin/devices', 'wrong', 'POST', {})).status, 401);
  for (const [id, credential] of [['device-one', 'b'.repeat(40)], ['device-two', 'c'.repeat(40)]]) assert.equal((await call('/v0/admin/devices', env.ADMIN_TOKEN, 'POST', { id, credential })).status, 201);
  for (let i = 0; i < 2; i++) assert.equal((await call('/v0/admin/events', env.ADMIN_TOKEN, 'POST', { event: core, variant: 'A', priority: 'normal' })).status, 200);
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM events').first()).n, 1);
  assert.equal((await env.DB.prepare('SELECT COUNT(*) AS n FROM deliveries').first()).n, 2);
  assert.equal((await call('/v0/admin/events', env.ADMIN_TOKEN, 'POST', { event: { ...core, amountMinor: '200000' }, variant: 'A', priority: 'normal' })).status, 409);
  assert.equal((await call('/v0/device/ack', 'b'.repeat(40), 'POST', { eventId: core.eventId })).status, 200);
  assert.equal((await call('/v0/device/ack', 'b'.repeat(40), 'POST', { eventId: core.eventId })).status, 200);
  const first = await (await call('/v0/device/event?id=' + core.eventId, 'b'.repeat(40))).json();
  const second = await (await call('/v0/device/event?id=' + core.eventId, 'c'.repeat(40))).json();
  assert.equal(first.replay, true); assert.equal(second.replay, false);
  const replay = await (await call('/v0/device/replay?after=0', 'b'.repeat(40))).json();
  assert.equal(replay.events.length, 1); assert.equal(replay.events[0].replay, true);
  assert.equal((await call('/v0/device/replay?after=NaN', 'b'.repeat(40))).status, 400);
  assert.notEqual(await hash('b'.repeat(40)), 'b'.repeat(40));
});
