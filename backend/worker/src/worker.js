/**
 * BridgeNotiBank — Production Cloudflare Worker Backend (v1.0).
 *
 * Implements Phase 3 & Phase 5 architecture (Tickets 11, 12, 13, 16, 17):
 * - Health check & diagnostic status
 * - Single-Owner Bootstrap via OWNER_ADMIN_SECRET (no TOFU)
 * - 10-minute One-Time Pairing Code, Pending Request, Approval & Revoke
 * - Idempotent Credit Event Ingestion with Monotonic serverSequence & FCM Dispatch
 * - Cursor-based Sync replay & Per-device Acknowledgement (Device-ACK)
 * - Telegram Routing Fallback (Group+Topic -> Group -> User ID)
 * - Monthly Archive State Machine & 24h Cleanup / Restore Drill
 */

import { sendTelegramWithFallback, formatEventTelegramMessage } from "./telegram.js";
import { prepareArchive, verifyArchive, cleanupArchive, restoreArchive, sha256Hex } from "./archive.js";

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const now = typeof env.now === "function" ? env.now : () => Date.now();

    // 1. Health check (Public)
    if (request.method === "GET" && (url.pathname === "/health" || url.pathname === "/api/v1/health")) {
      return jsonResponse({ status: "healthy", timestamp: now() }, 200);
    }

    // 1b. App OTA Update Metadata & APK Proxy (for private GitHub release `ci-latest`)
    if (request.method === "GET" && url.pathname === "/api/v1/app/update") {
      return handleAppUpdateCheck(url, env);
    }
    if (request.method === "GET" && url.pathname === "/api/v1/app/update/download") {
      return handleAppUpdateDownload(env);
    }

    // 2. Owner Bootstrap (Protected by OWNER_ADMIN_SECRET)
    if (request.method === "POST" && url.pathname === "/api/v1/owner/bootstrap") {
      return handleOwnerBootstrap(request, env, now);
    }

    // 3. Pairing Request submission (Public, requires valid 6-digit code)
    if (request.method === "POST" && url.pathname === "/api/v1/pairing/request") {
      return handlePairingRequest(request, env, now);
    }

    // 4. Pairing Poll for issued credential (Public, one-time retrieval)
    if (request.method === "GET" && url.pathname === "/api/v1/pairing/poll") {
      return handlePairingPoll(url, env, now, request);
    }

    // Authenticated endpoints below:
    const auth = await authenticateRequest(request, env, now);
    if (!auth) {
      return jsonResponse({ error: "Unauthorized" }, 401);
    }

    // 5. Pairing Code Generation (Owner only)
    if (request.method === "POST" && url.pathname === "/api/v1/pairing/generate") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handlePairingGenerate(request, env, auth, now);
    }

    // 6. List Pending Pairing Requests (Owner only)
    if (request.method === "GET" && url.pathname === "/api/v1/pairing/pending") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handlePairingPending(env, now);
    }

    // 7. Approve Pairing Request (Owner only)
    if (request.method === "POST" && url.pathname === "/api/v1/pairing/approve") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handlePairingApprove(request, env, auth, now);
    }

    // 8. Device Management: List & Revoke (Owner only)
    if (request.method === "GET" && url.pathname === "/api/v1/devices") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleListDevices(env);
    }
    if (request.method === "POST" && url.pathname === "/api/v1/devices/revoke") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleRevokeDevice(request, env, now);
    }
    if (request.method === "POST" && url.pathname === "/api/v1/devices/fcm-token") {
      return handleRegisterFcmToken(request, env, auth, now);
    }

    // 9. Ingest Transaction Event (Owner/Sender only)
    if (request.method === "POST" && url.pathname === "/api/v1/events") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleIngestEvent(request, env, auth, now);
    }

    // 10. Cursor Sync (Owner, Receiver, POS)
    if (request.method === "GET" && url.pathname === "/api/v1/sync") {
      return handleCursorSync(url, env, auth, now);
    }

    // 11. Per-Device ACK Telemetry (Receiver, POS, Owner)
    if (request.method === "POST" && url.pathname === "/api/v1/ack") {
      return handleDeviceAck(request, env, auth, now);
    }

    // 12. Telegram Routing Configuration (Ticket 16 - Owner only)
    if (request.method === "GET" && url.pathname === "/api/v1/telegram/config") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleTelegramConfigGet(env);
    }
    if (request.method === "POST" && url.pathname === "/api/v1/telegram/config") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleTelegramConfigSet(request, env, now);
    }

    // 13. Monthly Archive State Machine (Ticket 17 - Owner only)
    if (request.method === "POST" && url.pathname === "/api/v1/archive/prepare") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleArchivePrepare(request, env, now);
    }
    if (request.method === "POST" && url.pathname === "/api/v1/archive/verify") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleArchiveVerify(request, env, now);
    }
    if (request.method === "POST" && url.pathname === "/api/v1/archive/cleanup") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleArchiveCleanup(request, env, now);
    }
    if (request.method === "POST" && url.pathname === "/api/v1/archive/restore") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleArchiveRestore(request, env);
    }
    if (request.method === "GET" && url.pathname === "/api/v1/archive/list") {
      if (auth.role !== "OWNER") return jsonResponse({ error: "Forbidden: Owner only" }, 403);
      return handleArchiveList(env);
    }

    return jsonResponse({ error: "Not Found" }, 404);
  }
};

// ============================================================================
// Authentication & Credential Helpers
// ============================================================================

async function authenticateRequest(request, env, now) {
  const authHeader = request.headers.get("Authorization") || "";
  if (!authHeader.startsWith("Bearer ")) {
    return null;
  }
  const token = authHeader.slice(7).trim();
  if (!token) return null;

  const credentialHash = await sha256Hex(token);
  const nowMs = now();

  // 1. Check owner_devices
  const owner = await env.DB.prepare(
    "SELECT device_id, name, revoked_at FROM owner_devices WHERE credential_hash = ? AND revoked_at IS NULL"
  ).bind(credentialHash).first();

  if (owner) {
    await env.DB.prepare("UPDATE owner_devices SET last_seen_at = ? WHERE device_id = ?")
      .bind(nowMs, owner.device_id).run();
    return { role: "OWNER", deviceId: owner.device_id, name: owner.name };
  }

  // 2. Check paired_devices (Receiver & POS)
  const device = await env.DB.prepare(
    "SELECT device_id, name, role, revoked_at FROM paired_devices WHERE credential_hash = ? AND revoked_at IS NULL"
  ).bind(credentialHash).first();

  if (device) {
    await env.DB.prepare("UPDATE paired_devices SET last_seen_at = ? WHERE device_id = ?")
      .bind(nowMs, device.device_id).run();
    return { role: device.role, deviceId: device.device_id, name: device.name };
  }

  return null;
}

// ============================================================================
// Handler Implementations
// ============================================================================

async function timingSafeEqualStrings(a, b) {
  const enc = new TextEncoder();
  const [hashA, hashB] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(String(a || ""))),
    crypto.subtle.digest("SHA-256", enc.encode(String(b || "")))
  ]);
  const bytesA = new Uint8Array(hashA);
  const bytesB = new Uint8Array(hashB);
  let diff = a.length === b.length ? 0 : 1;
  for (let i = 0; i < bytesA.length; i++) {
    diff |= bytesA[i] ^ bytesB[i];
  }
  return diff === 0;
}

async function enforceRateLimit(request, env, scope, maxRequests = 15, windowMs = 60_000, nowMs = Date.now()) {
  try {
    const ip = request.headers.get("CF-Connecting-IP") || request.headers.get("X-Forwarded-For") || "unknown";
    const bucketKey = `${scope}:${ip}`;
    await env.DB.prepare(
      `CREATE TABLE IF NOT EXISTS rate_limits (
         bucket_key TEXT PRIMARY KEY,
         count INTEGER NOT NULL,
         window_start INTEGER NOT NULL
       )`
    ).run();

    const row = await env.DB.prepare(
      "SELECT count, window_start FROM rate_limits WHERE bucket_key = ?"
    ).bind(bucketKey).first();

    if (!row || nowMs - Number(row.window_start) >= windowMs) {
      await env.DB.prepare(
        `INSERT INTO rate_limits (bucket_key, count, window_start)
         VALUES (?, 1, ?)
         ON CONFLICT(bucket_key) DO UPDATE SET count = 1, window_start = excluded.window_start`
      ).bind(bucketKey, nowMs).run();
      return null;
    }

    const nextCount = Number(row.count) + 1;
    if (nextCount > maxRequests) {
      return jsonResponse({ error: "Too many requests" }, 429);
    }

    await env.DB.prepare(
      "UPDATE rate_limits SET count = ? WHERE bucket_key = ?"
    ).bind(nextCount, bucketKey).run();
    return null;
  } catch {
    return null;
  }
}

/** Ticket 11: Owner Bootstrap via OWNER_ADMIN_SECRET */
async function handleOwnerBootstrap(request, env, now) {
  const limited = await enforceRateLimit(request, env, "owner_bootstrap", 10, 60_000, now());
  if (limited) return limited;
  const secretHeader = request.headers.get("X-Owner-Secret") || "";
  const authHeader = request.headers.get("Authorization") || "";
  const bearerSecret = authHeader.startsWith("Bearer ") ? authHeader.slice(7).trim() : "";
  const candidateSecret = secretHeader || bearerSecret;

  const expectedSecret = env.OWNER_ADMIN_SECRET;
  if (!expectedSecret || !(await timingSafeEqualStrings(candidateSecret, expectedSecret))) {
    return jsonResponse({ error: "Invalid or missing OWNER_ADMIN_SECRET" }, 401);
  }

  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const deviceId = (body.deviceId || "").trim();
  const name = (body.name || "Primary Sender").trim();
  if (!deviceId) {
    return jsonResponse({ error: "deviceId is required" }, 400);
  }

  const nowMs = now();
  const ownerToken = generateSecureToken();
  const credentialHash = await sha256Hex(ownerToken);

  await env.DB.prepare(
    `INSERT INTO owner_devices (device_id, name, credential_hash, created_at, last_seen_at, revoked_at)
     VALUES (?, ?, ?, ?, ?, NULL)
     ON CONFLICT(device_id) DO UPDATE SET
       name = excluded.name,
       credential_hash = excluded.credential_hash,
       last_seen_at = excluded.last_seen_at,
       revoked_at = NULL`
  ).bind(deviceId, name, credentialHash, nowMs, nowMs).run();

  return jsonResponse({
    success: true,
    ownerToken,
    deviceId,
    role: "OWNER"
  }, 200);
}

/** Ticket 12: Generate 10-minute One-Time Pairing Code */
async function handlePairingGenerate(request, env, auth, now) {
  const nowMs = now();
  const expiresAt = nowMs + 10 * 60 * 1000; // 10 minutes TTL
  let code = null;

  for (let attempt = 0; attempt < 3; attempt++) {
    const buf = new Uint32Array(1);
    crypto.getRandomValues(buf);
    const candidate = String(100000 + (buf[0] % 900000));
    try {
      await env.DB.prepare(
        `INSERT INTO pairing_codes (code, created_by, created_at, expires_at, status)
         VALUES (?, ?, ?, ?, 'PENDING')`
      ).bind(candidate, auth.deviceId, nowMs, expiresAt).run();
      code = candidate;
      break;
    } catch (err) {
      if (attempt === 2) throw err;
    }
  }

  return jsonResponse({
    success: true,
    code,
    expiresAt
  }, 201);
}

/** Ticket 12: Device submits Pairing Request */
async function handlePairingRequest(request, env, now) {
  const limited = await enforceRateLimit(request, env, "pairing_request", 15, 60_000, now());
  if (limited) return limited;
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const code = (body.code || "").trim();
  const deviceId = (body.deviceId || "").trim();
  const name = (body.name || "Device").trim();
  const role = (body.role || "").toUpperCase().trim();

  if (!code || !deviceId || (role !== "RECEIVER" && role !== "POS")) {
    return jsonResponse({ error: "code, deviceId, and valid role (RECEIVER/POS) are required" }, 400);
  }

  const nowMs = now();
  const existing = await env.DB.prepare(
    "SELECT code, expires_at, status FROM pairing_codes WHERE code = ?"
  ).bind(code).first();

  if (!existing || existing.status !== "PENDING" || existing.expires_at <= nowMs) {
    return jsonResponse({ error: "Pairing code is invalid, expired, or already used" }, 400);
  }

  const updateResult = await env.DB.prepare(
    `UPDATE pairing_codes
     SET status = 'REQUESTED',
         requested_device_id = ?,
         requested_name = ?,
         requested_role = ?,
         requested_at = ?
     WHERE code = ? AND status = 'PENDING' AND expires_at > ?`
  ).bind(deviceId, name, role, nowMs, code, nowMs).run();

  if (!updateResult?.meta?.changes) {
    return jsonResponse({ error: "Pairing code is invalid, expired, or already claimed" }, 409);
  }

  return jsonResponse({
    success: true,
    status: "REQUESTED"
  }, 200);
}

/** Ticket 12: List Pending Pairing Requests for Owner */
async function handlePairingPending(env, now) {
  const nowMs = now();
  const rows = await env.DB.prepare(
    `SELECT code, requested_device_id, requested_name, requested_role, requested_at, expires_at
     FROM pairing_codes
     WHERE status = 'REQUESTED' AND expires_at > ?
     ORDER BY requested_at ASC`
  ).bind(nowMs).all();

  const pending = (rows.results || []).map(r => ({
    code: r.code,
    deviceId: r.requested_device_id,
    name: r.requested_name,
    role: r.requested_role,
    requestedAt: r.requested_at,
    expiresAt: r.expires_at
  }));

  return jsonResponse({ pending }, 200);
}

/** Ticket 12: Owner Approves Pairing Request */
async function handlePairingApprove(request, env, auth, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const code = (body.code || "").trim();
  const deviceId = (body.deviceId || "").trim();
  const nowMs = now();

  const req = await env.DB.prepare(
    `SELECT code, requested_device_id, requested_name, requested_role, expires_at, status
     FROM pairing_codes
     WHERE code = ? AND requested_device_id = ? AND status = 'REQUESTED' AND expires_at > ?`
  ).bind(code, deviceId, nowMs).first();

  if (!req) {
    return jsonResponse({ error: "Matching pending pairing request not found or expired" }, 400);
  }

  const deviceToken = generateSecureToken();
  const credentialHash = await sha256Hex(deviceToken);

  // Register in paired_devices
  await env.DB.prepare(
    `INSERT INTO paired_devices (device_id, name, role, credential_hash, paired_at, last_seen_at, revoked_at)
     VALUES (?, ?, ?, ?, ?, ?, NULL)
     ON CONFLICT(device_id) DO UPDATE SET
       name = excluded.name,
       role = excluded.role,
       credential_hash = excluded.credential_hash,
       paired_at = excluded.paired_at,
       last_seen_at = excluded.last_seen_at,
       revoked_at = NULL`
  ).bind(deviceId, req.requested_name, req.requested_role, credentialHash, nowMs, nowMs).run();

  // Mark pairing code as APPROVED and store one-time token for device poll
  await env.DB.prepare(
    `UPDATE pairing_codes
     SET status = 'APPROVED',
         issued_credential_hash = ?,
         one_time_token = ?,
         approved_at = ?
     WHERE code = ?`
  ).bind(credentialHash, deviceToken, nowMs, code).run();

  return jsonResponse({
    success: true,
    deviceId,
    role: req.requested_role
  }, 200);
}

/** Ticket 12: Device Polls for Issued Credential */
async function handlePairingPoll(url, env, now, request = null) {
  if (request) {
    const limited = await enforceRateLimit(request, env, "pairing_poll", 30, 60_000, now());
    if (limited) return limited;
  }
  const code = (url.searchParams.get("code") || "").trim();
  const deviceId = (url.searchParams.get("deviceId") || "").trim();
  if (!code || !deviceId) {
    return jsonResponse({ error: "code and deviceId query parameters are required" }, 400);
  }

  const nowMs = now();
  const row = await env.DB.prepare(
    "SELECT status, requested_role, one_time_token, expires_at FROM pairing_codes WHERE code = ? AND requested_device_id = ?"
  ).bind(code, deviceId).first();

  if (!row || row.expires_at <= nowMs) {
    return jsonResponse({ status: "EXPIRED_OR_NOT_FOUND" }, 404);
  }

  if (row.status === "REQUESTED") {
    return jsonResponse({ status: "PENDING" }, 200);
  }

  if (row.status === "APPROVED" && row.one_time_token) {
    const token = row.one_time_token;
    // Consume one-time token atomically so concurrent polls cannot both read it
    const consumeRes = await env.DB.prepare(
      "UPDATE pairing_codes SET status = 'USED', one_time_token = NULL WHERE code = ? AND status = 'APPROVED'"
    ).bind(code).run();

    if (!consumeRes?.meta?.changes) {
      return jsonResponse({ status: "USED" }, 409);
    }

    return jsonResponse({
      status: "APPROVED",
      deviceToken: token,
      role: row.requested_role
    }, 200);
  }

  return jsonResponse({ status: row.status }, 200);
}

/** Ticket 12: List Paired Devices */
async function handleListDevices(env) {
  const rows = await env.DB.prepare(
    `SELECT device_id, name, role, paired_at, last_seen_at, last_sync_seq, revoked_at
     FROM paired_devices
     ORDER BY paired_at DESC`
  ).all();

  return jsonResponse({ devices: rows.results || [] }, 200);
}

/** Ticket 12: Revoke Paired Device */
async function handleRevokeDevice(request, env, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const deviceId = (body.deviceId || "").trim();
  if (!deviceId) return jsonResponse({ error: "deviceId is required" }, 400);

  const nowMs = now();
  const revokeRes = await env.DB.prepare(
    "UPDATE paired_devices SET revoked_at = ? WHERE device_id = ?"
  ).bind(nowMs, deviceId).run();

  if (!revokeRes?.meta?.changes) {
    return jsonResponse({ error: "Device not found" }, 404);
  }

  return jsonResponse({ success: true, revokedDeviceId: deviceId }, 200);
}

async function handleRegisterFcmToken(request, env, auth, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const fcmToken = (body.fcmToken || "").trim();
  if (!fcmToken) {
    return jsonResponse({ error: "fcmToken is required" }, 400);
  }

  const nowMs = now();
  await env.DB.prepare(
    "UPDATE paired_devices SET fcm_token = ?, last_seen_at = ? WHERE device_id = ?"
  ).bind(fcmToken, nowMs, auth.deviceId).run();

  return jsonResponse({ success: true, deviceId: auth.deviceId }, 200);
}

/** Ticket 13: Idempotent Event Ingestion */
async function handleIngestEvent(request, env, auth, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const eventId = (body.eventId || "").trim();
  const sourcePackage = (body.sourcePackage || "").trim();
  const bankLabel = (body.bankLabel || "").trim();
  const direction = (body.direction || "").trim();
  const amountMinor = Number(body.amountMinor);
  const currency = (body.currency || "VND").trim();
  const scale = Number(body.scale ?? 0);
  const accountMasked = (body.accountMasked || "").trim();
  const memo = body.memo ? String(body.memo).trim() : null;
  const observedAt = Number(body.observedAt);
  const occurredAt = body.occurredAt ? Number(body.occurredAt) : null;

  // Strict Draft v1 validation: credit only, positive safe-integer amountMinor, valid scale
  if (
    !eventId ||
    eventId.length > 128 ||
    !sourcePackage ||
    !bankLabel ||
    direction !== "credit" ||
    !Number.isInteger(amountMinor) ||
    amountMinor <= 0 ||
    amountMinor > Number.MAX_SAFE_INTEGER ||
    !Number.isInteger(scale) ||
    scale < 0
  ) {
    return jsonResponse({ error: "Invalid event: direction must be credit and amountMinor > 0" }, 400);
  }

  // Idempotency check: if event_id already accepted, return existing sequence without error
  const existing = await env.DB.prepare(
    "SELECT server_sequence, accepted_at FROM events WHERE event_id = ?"
  ).bind(eventId).first();

  if (existing) {
    return jsonResponse({
      success: true,
      eventId,
      serverSequence: existing.server_sequence,
      acceptedAt: existing.accepted_at,
      duplicate: true
    }, 200);
  }

  const nowMs = now();

  // Monotonic gap-free server_sequence allocation
  const watermarkRow = await env.DB.prepare(
    "SELECT last_sequence FROM sequence_watermark WHERE name = 'events'"
  ).first();

  const nextSeq = (watermarkRow ? Number(watermarkRow.last_sequence) : 0) + 1;

  await env.DB.batch([
    env.DB.prepare("UPDATE sequence_watermark SET last_sequence = ?, updated_at = ? WHERE name = 'events'")
      .bind(nextSeq, nowMs),
    env.DB.prepare(
      `INSERT INTO events (
         event_id, sender_id, server_sequence, source_package, bank_label,
         direction, amount_minor, currency, scale, account_masked, memo,
         observed_at, occurred_at, accepted_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
    ).bind(
      eventId, auth.deviceId, nextSeq, sourcePackage, bankLabel,
      direction, amountMinor, currency, scale, accountMasked, memo,
      observedAt || nowMs, occurredAt, nowMs
    )
  ]);

  // Async FCM dispatch (will dispatch to active paired devices)
  await dispatchFcmPush(env, {
    eventId,
    bankLabel,
    direction,
    amountMinor,
    currency,
    scale,
    accountMasked,
    observedAt: observedAt || nowMs,
    serverAcceptedAt: nowMs,
    serverSequence: nextSeq
  });

  // Async Telegram dispatch (Ticket 16) unless Sender already sent directly
  if (body.skipTelegram !== true) {
    await dispatchTelegramPush(env, {
      eventId,
      bankLabel,
      amountMinor,
      currency,
      scale,
      accountMasked,
      memo,
      observedAt: observedAt || nowMs,
      serverSequence: nextSeq
    });
  }

  return jsonResponse({
    success: true,
    eventId,
    serverSequence: nextSeq,
    acceptedAt: nowMs,
    duplicate: false
  }, 201);
}

/** Ticket 13: Cursor Sync Replay */
async function handleCursorSync(url, env, auth, now) {
  const rawCursor = url.searchParams.get("cursor") ?? "0";
  const rawLimit = url.searchParams.get("limit") ?? "50";
  if (!/^\d+$/.test(rawCursor) || !/^\d+$/.test(rawLimit)) {
    return jsonResponse({ error: "cursor and limit must be non-negative integers" }, 400);
  }
  const cursor = Number(rawCursor);
  const limit = Math.min(Math.max(Number(rawLimit), 1), 100);

  const rows = await env.DB.prepare(
    `SELECT event_id, sender_id, server_sequence, source_package, bank_label,
            direction, amount_minor, currency, scale, account_masked, memo,
            observed_at, occurred_at, accepted_at
     FROM events
     WHERE server_sequence > ?
     ORDER BY server_sequence ASC
     LIMIT ?`
  ).bind(cursor, limit).all();

  const events = (rows.results || []).map(r => ({
    eventId: r.event_id,
    senderId: r.sender_id,
    serverSequence: r.server_sequence,
    sourcePackage: r.source_package,
    bankLabel: r.bank_label,
    direction: r.direction,
    amountMinor: r.amount_minor,
    currency: r.currency,
    scale: r.scale,
    accountMasked: r.account_masked,
    memo: r.memo,
    observedAt: r.observed_at,
    occurredAt: r.occurred_at,
    acceptedAt: r.accepted_at
  }));

  const lastSeq = events.length > 0 ? events[events.length - 1].serverSequence : cursor;

  // Update caller device last_seen_at and last_sync_seq
  if (auth.role !== "OWNER") {
    await env.DB.prepare(
      "UPDATE paired_devices SET last_seen_at = ?, last_sync_seq = MAX(last_sync_seq, ?) WHERE device_id = ?"
    ).bind(now(), lastSeq, auth.deviceId).run();
  }

  return jsonResponse({
    success: true,
    cursor: lastSeq,
    count: events.length,
    events
  }, 200);
}

/** Ticket 13: Per-Device ACK Telemetry */
async function handleDeviceAck(request, env, auth, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const acks = Array.isArray(body) ? body : [body];
  if (acks.length > 50) {
    return jsonResponse({ error: "Batch acks limited to 50 items" }, 400);
  }
  const nowMs = now();

  const statements = [];
  for (const ack of acks) {
    if (!ack.eventId) continue;
    statements.push(
      env.DB.prepare(
        `INSERT INTO device_acks (
           device_id, event_id, server_sequence, fcm_received_at,
           db_persisted_at, popup_shown_at, ack_sent_at, recorded_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
         ON CONFLICT(device_id, event_id) DO UPDATE SET
           server_sequence = MAX(device_acks.server_sequence, excluded.server_sequence),
           fcm_received_at = COALESCE(device_acks.fcm_received_at, excluded.fcm_received_at),
           db_persisted_at = COALESCE(device_acks.db_persisted_at, excluded.db_persisted_at),
           popup_shown_at = COALESCE(device_acks.popup_shown_at, excluded.popup_shown_at),
           ack_sent_at = COALESCE(device_acks.ack_sent_at, excluded.ack_sent_at),
           recorded_at = excluded.recorded_at`
      ).bind(
        auth.deviceId,
        ack.eventId,
        Number(ack.serverSequence || 0),
        ack.fcmReceivedAt ? Number(ack.fcmReceivedAt) : null,
        ack.dbPersistedAt ? Number(ack.dbPersistedAt) : null,
        ack.popupShownAt ? Number(ack.popupShownAt) : null,
        ack.ackSentAt ? Number(ack.ackSentAt) : null,
        nowMs
      )
    );
  }

  if (statements.length > 0) {
    await env.DB.batch(statements);
  }

  return jsonResponse({ success: true, ackedCount: statements.length }, 200);
}

async function fetchCiLatestRelease(env) {
  const fetchFn = env.fetch || fetch;
  const repo = env.GITHUB_REPO || "ngoloc2k4/BridgeNotiBank";
  const headers = {
    "Accept": "application/vnd.github+json",
    "User-Agent": "BridgeNotiBank-Worker/1.0"
  };
  if (env.GITHUB_TOKEN) {
    headers["Authorization"] = `Bearer ${env.GITHUB_TOKEN}`;
  }
  const res = await fetchFn(`https://api.github.com/repos/${repo}/releases/tags/ci-latest`, { headers });
  if (!res || !res.ok) {
    return { errorStatus: res ? res.status : 502 };
  }
  return { release: await res.json(), headers, fetchFn };
}

async function handleAppUpdateCheck(url, env) {
  const { release, errorStatus, headers, fetchFn } = await fetchCiLatestRelease(env);
  if (errorStatus) {
    return jsonResponse({ error: "Cannot fetch release metadata", status: errorStatus }, 502);
  }
  const assets = release.assets || [];
  const versionAsset = assets.find(a => a.name === "version.json");
  let meta = { versionCode: 0, versionName: release.name || "ci-latest", apkName: "bridgenotibank-phase0-release.apk" };
  if (versionAsset) {
    const assetRes = await fetchFn(versionAsset.url, {
      headers: { ...headers, "Accept": "application/octet-stream" }
    });
    if (assetRes && assetRes.ok) {
      meta = await assetRes.json();
    }
  }
  return jsonResponse({
    ...meta,
    publishedAt: release.published_at || null,
    apkUrl: `${url.origin}/api/v1/app/update/download`
  }, 200);
}

async function handleAppUpdateDownload(env) {
  const { release, errorStatus, headers, fetchFn } = await fetchCiLatestRelease(env);
  if (errorStatus) {
    return jsonResponse({ error: "Cannot fetch release APK", status: errorStatus }, 502);
  }
  const assets = release.assets || [];
  const apkAsset = assets.find(a => a.name === "bridgenotibank-phase0-release.apk")
    || assets.find(a => a.name && a.name.endsWith(".apk"));
  if (!apkAsset) {
    return jsonResponse({ error: "APK asset not found in ci-latest" }, 404);
  }
  const apkRes = await fetchFn(apkAsset.url, {
    headers: { ...headers, "Accept": "application/octet-stream" },
    redirect: "follow"
  });
  if (!apkRes || !apkRes.ok) {
    return jsonResponse({ error: "Failed to download APK asset" }, 502);
  }
  return new Response(apkRes.body, {
    status: 200,
    headers: {
      "Content-Type": "application/vnd.android.package-archive",
      "Content-Disposition": `attachment; filename="${apkAsset.name}"`
    }
  });
}

// ============================================================================
// Internal Utilities & FCM Dispatch
// ============================================================================

const fcmOAuthCache = new Map();

function base64UrlEncode(input) {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : new Uint8Array(input);
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function pemToArrayBuffer(pem) {
  const b64 = pem
    .replace(/-----BEGIN [^-]+-----/g, "")
    .replace(/-----END [^-]+-----/g, "")
    .replace(/\s+/g, "");
  const binary = atob(b64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes.buffer;
}

async function resolveFcmAuth(env, fetchFn) {
  if (env.FCM_SERVICE_ACCOUNT_JSON) {
    try {
      const sa = typeof env.FCM_SERVICE_ACCOUNT_JSON === "string"
        ? JSON.parse(env.FCM_SERVICE_ACCOUNT_JSON)
        : env.FCM_SERVICE_ACCOUNT_JSON;
      if (sa && sa.client_email && sa.private_key) {
        const projectId = env.FCM_PROJECT_ID || sa.project_id || "bridgenotibank";
        const cacheKey = `${sa.client_email}:${projectId}`;
        const cached = fcmOAuthCache.get(cacheKey);
        if (cached && cached.expiresAtMs > Date.now() + 60_000) {
          return { accessToken: cached.accessToken, projectId };
        }

        const tokenUri = sa.token_uri || "https://oauth2.googleapis.com/token";
        const nowSec = Math.floor(Date.now() / 1000);
        const header = base64UrlEncode(JSON.stringify({ alg: "RS256", typ: "JWT" }));
        const claims = base64UrlEncode(JSON.stringify({
          iss: sa.client_email,
          scope: "https://www.googleapis.com/auth/firebase.messaging",
          aud: tokenUri,
          iat: nowSec,
          exp: nowSec + 3600
        }));
        const signingInput = `${header}.${claims}`;
        const key = await crypto.subtle.importKey(
          "pkcs8",
          pemToArrayBuffer(sa.private_key),
          { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
          false,
          ["sign"]
        );
        const signature = await crypto.subtle.sign(
          "RSASSA-PKCS1-v1_5",
          key,
          new TextEncoder().encode(signingInput)
        );
        const assertion = `${signingInput}.${base64UrlEncode(signature)}`;

        const tokenRes = await fetchFn(tokenUri, {
          method: "POST",
          headers: { "Content-Type": "application/x-www-form-urlencoded" },
          body: `grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${encodeURIComponent(assertion)}`
        });
        if (tokenRes && tokenRes.ok) {
          const tokenData = await tokenRes.json();
          if (tokenData && tokenData.access_token) {
            const ttlMs = (Number(tokenData.expires_in) || 3600) * 1000;
            fcmOAuthCache.set(cacheKey, {
              accessToken: tokenData.access_token,
              expiresAtMs: Date.now() + ttlMs
            });
            return { accessToken: tokenData.access_token, projectId };
          }
        }
      }
    } catch {
      // Fall through to static FCM_ACCESS_TOKEN if configured
    }
  }

  if (env.FCM_ACCESS_TOKEN) {
    return {
      accessToken: env.FCM_ACCESS_TOKEN,
      projectId: env.FCM_PROJECT_ID || "bridgenotibank"
    };
  }
  return null;
}

async function dispatchFcmPush(env, event) {
  // Query paired devices with registered fcm_token
  const devices = await env.DB.prepare(
    "SELECT device_id, fcm_token FROM paired_devices WHERE revoked_at IS NULL AND fcm_token IS NOT NULL"
  ).all();

  const targets = (devices.results || []).filter(d => Boolean(d.fcm_token));
  if (targets.length === 0) {
    return;
  }

  const fetchFn = env.fetch || fetch;
  const auth = await resolveFcmAuth(env, fetchFn);
  if (!auth || !auth.accessToken) {
    return;
  }

  // FCM v1 HTTP dispatch
  for (const target of targets) {
    try {
      const res = await fetchFn(
        `https://fcm.googleapis.com/v1/projects/${auth.projectId}/messages:send`,
        {
          method: "POST",
          headers: {
            "Authorization": `Bearer ${auth.accessToken}`,
            "Content-Type": "application/json"
          },
          body: JSON.stringify({
            message: {
              token: target.fcm_token,
              data: {
                variant: "A",
                eventId: event.eventId,
                bankLabel: event.bankLabel,
                direction: event.direction || "credit",
                amountMinor: String(event.amountMinor),
                currency: event.currency || "VND",
                scale: String(event.scale ?? 0),
                accountMasked: event.accountMasked || "***",
                observedAt: String(event.observedAt || Date.now()),
                serverAcceptedAt: String(event.serverAcceptedAt || event.observedAt || Date.now()),
                serverSequence: String(event.serverSequence)
              },
              android: { priority: "high" }
            }
          })
        }
      );
      if (res && (res.status === 404 || res.status === 410)) {
        await env.DB.prepare(
          "UPDATE paired_devices SET fcm_token = NULL WHERE device_id = ?"
        ).bind(target.device_id).run();
      }
    } catch {
      // Ignore background push failure; device will recover via Cursor sync
    }
  }
}

async function dispatchTelegramPush(env, event) {
  try {
    const config = await env.DB.prepare(
      "SELECT bot_token, target_user_id, group_id, topic_id, enabled FROM telegram_config WHERE id = 1 AND enabled = 1"
    ).first();

    if (!config || !config.bot_token || !config.target_user_id) {
      return;
    }

    const messageText = formatEventTelegramMessage(event);
    await sendTelegramWithFallback({
      botToken: config.bot_token,
      targetUserId: config.target_user_id,
      groupId: config.group_id,
      topicId: config.topic_id,
      text: messageText,
      fetchFn: env.fetch || fetch
    });
  } catch {
    // Non-blocking: Telegram failure never blocks event acceptance or device delivery
  }
}

async function handleTelegramConfigGet(env) {
  const config = await env.DB.prepare(
    "SELECT target_user_id, group_id, topic_id, enabled, updated_at FROM telegram_config WHERE id = 1"
  ).first();

  if (!config) {
    return jsonResponse({ configured: false }, 200);
  }

  return jsonResponse({
    configured: true,
    targetUserId: config.target_user_id,
    groupId: config.group_id,
    topicId: config.topic_id,
    enabled: config.enabled === 1,
    updatedAt: config.updated_at
  }, 200);
}

async function handleTelegramConfigSet(request, env, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const botToken = (body.botToken || "").trim();
  const targetUserId = (body.targetUserId || "").trim();
  const groupId = body.groupId ? String(body.groupId).trim() : null;
  const topicId = body.topicId ? String(body.topicId).trim() : null;
  const enabled = body.enabled !== false ? 1 : 0;

  if (!botToken || !targetUserId) {
    return jsonResponse({ error: "botToken and targetUserId are required" }, 400);
  }

  const nowMs = now();
  await env.DB.prepare(
    `INSERT INTO telegram_config (id, bot_token, target_user_id, group_id, topic_id, enabled, updated_at)
     VALUES (1, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(id) DO UPDATE SET
       bot_token = excluded.bot_token,
       target_user_id = excluded.target_user_id,
       group_id = excluded.group_id,
       topic_id = excluded.topic_id,
       enabled = excluded.enabled,
       updated_at = excluded.updated_at`
  ).bind(botToken, targetUserId, groupId, topicId, enabled, nowMs).run();

  return jsonResponse({ success: true, targetUserId, groupId, topicId, enabled: enabled === 1 }, 200);
}

async function handleArchivePrepare(request, env, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const yearMonth = (body.yearMonth || "").trim();
  if (!yearMonth) return jsonResponse({ error: "yearMonth is required (e.g. 2026-10)" }, 400);

  try {
    const res = await prepareArchive(env, yearMonth, now());
    return jsonResponse({ success: true, ...res }, 200);
  } catch (err) {
    return jsonResponse({ error: err?.message || String(err) }, 400);
  }
}

async function handleArchiveVerify(request, env, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const archiveId = (body.archiveId || "").trim();
  const downloadedJson = typeof body.downloadedJson === "string" ? body.downloadedJson : JSON.stringify(body.downloadedJson || []);
  const downloadedCsv = (body.downloadedCsv || "").toString();

  if (!archiveId || !downloadedJson) {
    return jsonResponse({ error: "archiveId and downloadedJson are required" }, 400);
  }

  const res = await verifyArchive(env, archiveId, downloadedJson, downloadedCsv, now());
  if (!res.ok) {
    return jsonResponse({ error: res.error }, 400);
  }
  return jsonResponse(res, 200);
}

async function handleArchiveCleanup(request, env, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const archiveId = (body.archiveId || "").trim();
  if (!archiveId) return jsonResponse({ error: "archiveId is required" }, 400);

  const res = await cleanupArchive(env, archiveId, now());
  if (!res.ok) {
    return jsonResponse({ error: res.error }, 400);
  }
  return jsonResponse(res, 200);
}

async function handleArchiveRestore(request, env) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const jsonContent = body.jsonContent || body.events || body;
  const res = await restoreArchive(env, jsonContent);
  if (!res.ok) {
    return jsonResponse({ error: res.error }, 400);
  }
  return jsonResponse(res, 200);
}

async function handleArchiveList(env) {
  const rows = await env.DB.prepare(
    "SELECT archive_id, year_month, status, event_count, total_amount_minor, json_sha256, csv_sha256, prepared_at, verified_at, cleaned_at FROM monthly_archives ORDER BY prepared_at DESC"
  ).all();

  return jsonResponse({ archives: rows.results || [] }, 200);
}

function jsonResponse(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Cache-Control": "no-store"
    }
  });
}

function generateSecureToken() {
  const bytes = new Uint8Array(32);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, b => b.toString(16).padStart(2, "0")).join("");
}
