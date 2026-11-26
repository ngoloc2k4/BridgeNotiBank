import { hash } from './common.mjs';
const maximumFile = 128 * 1024;
function token(env) {
  if (env.TELEGRAM_DISABLED === 'true') throw new Error('telegram_disabled');
  if (!/^[0-9]{5,16}:[A-Za-z0-9_-]{20,100}$/.test(env.TELEGRAM_BOT_TOKEN || '') || !/^-?[0-9]{1,20}$/.test(env.TELEGRAM_CHAT_ID || '')) throw new Error('telegram_not_configured');
  return env.TELEGRAM_BOT_TOKEN;
}
async function api(env, method, data) {
  const response = await fetch(`https://api.telegram.org/bot${token(env)}/${method}`, { method: 'POST', body: data instanceof FormData ? data : JSON.stringify(data), headers: data instanceof FormData ? {} : { 'Content-Type': 'application/json' }, signal: AbortSignal.timeout(10000) });
  const result = await response.json(); if (!response.ok || !result.ok) throw new Error('telegram_failed'); return result.result;
}
export async function upload(env, name, content) {
  const bytes = new TextEncoder().encode(content); if (bytes.length > maximumFile) throw new Error('archive_part_limit');
  const data = new FormData(); data.set('chat_id', env.TELEGRAM_CHAT_ID); data.set('disable_notification', 'true');
  data.set('document', new Blob([bytes], { type: 'application/octet-stream' }), name);
  const result = await api(env, 'sendDocument', data);
  if (!result.document?.file_id) throw new Error('telegram_receipt_missing');
  return { fileId: result.document.file_id, messageId: result.message_id, sha256: await hash(bytes), bytes: bytes.length };
}
export async function download(env, fileId) {
  const file = await api(env, 'getFile', { file_id: fileId });
  if (!file.file_path || !/^[a-zA-Z0-9_./-]+$/.test(file.file_path) || file.file_path.includes('..') || file.file_size > maximumFile) throw new Error('telegram_file_invalid');
  const response = await fetch(`https://api.telegram.org/file/bot${token(env)}/${file.file_path}`, { redirect: 'error', signal: AbortSignal.timeout(10000) });
  if (!response.ok) throw new Error('telegram_download_failed');
  const reader = response.body.getReader(); const chunks = []; let size = 0;
  while (true) { const { done, value } = await reader.read(); if (done) break; size += value.length; if (size > maximumFile) { await reader.cancel(); throw new Error('archive_part_limit'); } chunks.push(value); }
  const bytes = new Uint8Array(size); let pos = 0; for (const chunk of chunks) { bytes.set(chunk, pos); pos += chunk.length; } return bytes;
}
export async function relayTick(env, now = Date.now()) {
  if (env.TELEGRAM_DISABLED === 'true' || env.TELEGRAM_REALTIME !== 'true') return;
  token(env);
  const row = await env.DB.prepare("SELECT r.event_id,r.attempts,e.payload FROM relay r JOIN events e ON e.event_id=r.event_id WHERE r.state!='sent' AND r.next_at<=? AND r.lease_until<=? AND r.attempts<48 AND r.expires_at>? ORDER BY e.sequence LIMIT 1").bind(now, now, now).first();
  if (!row) {
    await env.DB.prepare("UPDATE relay SET state='expired' WHERE state!='sent' AND expires_at<=?").bind(now).run();
    return;
  }
  const claimed = await env.DB.prepare("UPDATE relay SET lease_until=? WHERE event_id=? AND lease_until<=? AND state!='sent' RETURNING event_id").bind(now + 60000, row.event_id, now).first();
  if (!claimed) return;
  let state = 'failed';
  try { const e = JSON.parse(row.payload); await api(env, 'sendMessage', { chat_id: env.TELEGRAM_CHAT_ID, text: `${e.bankLabel}\n${e.direction} ${e.amountMinor} (minor, scale ${e.scale}) ${e.currency}\n${e.eventId}`, disable_notification: true }); state = 'sent'; } catch { /* only finite status persists; credentials/provider responses are never logged */ }
  await env.DB.prepare('UPDATE relay SET state=?,attempts=attempts+1,next_at=?,lease_until=0 WHERE event_id=?').bind(state, now + Math.min(3600000, 30000 * 2 ** row.attempts), row.event_id).run();
}
