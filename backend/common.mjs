export const json = (body, status = 200) => Response.json(body, { status, headers: { 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' } });
export const idPattern = /^[A-Za-z0-9_-]{8,80}$/;
export async function hash(value) {
  const bytes = typeof value === 'string' ? new TextEncoder().encode(value) : value;
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), x => x.toString(16).padStart(2, '0')).join('');
}
export function sensitive(text) {
  return /otp|one.?time|verification|verify|xac.?thuc|mat.?khau|password|passcode|dang.?nhap|login|bao.?mat|security|authentication|authorization/i.test(text.normalize('NFD').replace(/\p{M}/gu, ''));
}
export function validateEvent(input) {
  const fields = ['eventId', 'bankLabel', 'amountMinor', 'currency', 'scale', 'direction'];
  if (!input || Array.isArray(input) || Object.keys(input).some(k => !fields.includes(k)) || !fields.every(k => Object.hasOwn(input, k))) throw new Error('invalid_event');
  if (typeof input.eventId !== 'string' || !idPattern.test(input.eventId) || typeof input.bankLabel !== 'string' || input.bankLabel.length < 1 || input.bankLabel.length > 60 || /[\x00-\x1f\x7f]/.test(input.bankLabel) || sensitive(input.bankLabel)) throw new Error('invalid_event');
  if (typeof input.amountMinor !== 'string' || !/^[1-9][0-9]{0,15}$/.test(input.amountMinor) || BigInt(input.amountMinor) > 9000000000000000n) throw new Error('invalid_amount');
  if (typeof input.currency !== 'string' || !/^[A-Z]{3}$/.test(input.currency) || !Number.isInteger(input.scale) || input.scale < 0 || input.scale > 3 || (input.currency === 'VND' && input.scale !== 0) || !['credit', 'debit'].includes(input.direction)) throw new Error('invalid_event');
  return Object.fromEntries(fields.map(key => [key, input[key]]));
}
export async function body(request, limit = 4096) {
  if (Number(request.headers.get('content-length')) > limit) throw new Error('body_too_large');
  const reader = request.body?.getReader(); if (!reader) throw new Error('invalid_body');
  const chunks = []; let size = 0;
  while (true) { const { done, value } = await reader.read(); if (done) break; size += value.byteLength; if (size > limit) { await reader.cancel(); throw new Error('body_too_large'); } chunks.push(value); }
  const bytes = new Uint8Array(size); let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
}
export const bearer = request => request.headers.get('Authorization')?.replace(/^Bearer /, '') || '';
export const validCredential = value => typeof value === 'string' && value.length >= 32 && value.length <= 256 && !/[\r\n]/.test(value);
export async function rate(env, key, limit, now = Date.now()) {
  const bucket = await hash(key + ':' + Math.floor(now / 60000));
  const row = await env.DB.prepare('INSERT INTO rate_limits(bucket,count,expires_at) VALUES (?,1,?) ON CONFLICT(bucket) DO UPDATE SET count=count+1 RETURNING count').bind(bucket, now + 120000).first();
  return row.count <= limit;
}
export const monthKey = ms => new Date(ms + 7 * 3600000).toISOString().slice(0, 7);
export function monthRange(month) {
  if (!/^20[2-9][0-9]-(0[1-9]|1[0-2])$/.test(month)) throw new Error('invalid_month');
  const [y, m] = month.split('-').map(Number);
  return [Date.UTC(y, m - 1, 1) - 7 * 3600000, Date.UTC(y, m, 1) - 7 * 3600000];
}
