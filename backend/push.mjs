// OAuth credentials exist only in Worker secrets, never recipient devices.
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
export async function push(env, target, event, variant, priority) {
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
