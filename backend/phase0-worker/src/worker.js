/**
 * BridgeNotiBank — Phase 0 Cloudflare Worker & D1 Synthetic Relay Stub.
 *
 * Implements only Phase 0 POS Go/No-Go probe endpoints:
 * - GET  /health
 * - POST /phase0/trigger
 * - GET  /phase0/sync
 * - POST /phase0/ack
 * - GET  /phase0/report
 */

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const now = typeof env.now === "function" ? env.now : () => Date.now();

    if (request.method === "GET" && url.pathname === "/health") {
      return jsonResponse({ status: "healthy", timestamp: now() }, 200);
    }

    if (!isAuthorized(request, env)) {
      return jsonResponse({ error: "Unauthorized" }, 401);
    }

    if (request.method === "POST" && url.pathname === "/phase0/trigger") {
      return handleTrigger(request, env, now);
    }
    if (request.method === "GET" && url.pathname === "/phase0/sync") {
      return handleSync(url, env);
    }
    if (request.method === "POST" && url.pathname === "/phase0/ack") {
      return handleAck(request, env, now);
    }
    if (request.method === "GET" && url.pathname === "/phase0/report") {
      return handleReport(env, now);
    }

    return jsonResponse({ error: "Not Found" }, 404);
  }
};

function isAuthorized(request, env) {
  const expected = env.PHASE0_TEST_TOKEN;
  if (!expected || typeof expected !== "string") {
    return false;
  }
  const auth = request.headers.get("Authorization") || "";
  const bearer = auth.startsWith("Bearer ") ? auth.slice(7).trim() : "";
  const headerToken = request.headers.get("X-Phase0-Token") || "";
  const candidate = bearer || headerToken;
  if (!candidate || candidate.length !== expected.length) {
    return false;
  }
  let diff = 0;
  for (let i = 0; i < expected.length; i++) {
    diff |= candidate.charCodeAt(i) ^ expected.charCodeAt(i);
  }
  return diff === 0;
}

async function handleTrigger(request, env, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const variant = body.variant ?? "A";
  if (variant !== "A" && variant !== "B") {
    return jsonResponse({ error: "variant must be 'A' or 'B'" }, 400);
  }

  const count = body.count ?? 1;
  if (!Number.isInteger(count) || count < 1 || count > 20) {
    return jsonResponse({ error: "count must be an integer between 1 and 20" }, 400);
  }

  const amountMinor = String(body.amountMinor ?? "100000");
  if (!/^\d+$/.test(amountMinor) || BigInt(amountMinor) <= 0n) {
    return jsonResponse({ error: "amountMinor must be a positive integer string" }, 400);
  }

  const bankLabel = String(body.bankLabel ?? "TPBank").trim() || "TPBank";
  const currency = String(body.currency ?? "VND").trim() || "VND";
  const scale = Number.isInteger(body.scale) ? body.scale : 0;
  const accountMasked = String(body.accountMasked ?? "***1234").trim() || "***1234";
  const fcmToken = typeof body.fcmToken === "string" ? body.fcmToken.trim() : "";

  const events = [];
  for (let i = 0; i < count; i++) {
    const serverAcceptedAt = now();
    const observedAt = Number.isInteger(body.observedAt) ? body.observedAt : serverAcceptedAt;
    const eventId = crypto.randomUUID();

    const insertRes = await env.PHASE0_DB.prepare(
      `INSERT INTO phase0_events (
        event_id, variant, bank_label, direction, amount_minor,
        currency, scale, account_masked, observed_at, server_accepted_at
      ) VALUES (?, ?, ?, 'credit', ?, ?, ?, ?, ?, ?)`
    )
      .bind(
        eventId,
        variant,
        bankLabel,
        amountMinor,
        currency,
        scale,
        accountMasked,
        observedAt,
        serverAcceptedAt
      )
      .run();

    const serverSequence = insertRes.meta.last_row_id;
    const eventRecord = {
      schemaVersion: 1,
      eventId,
      variant,
      bankLabel,
      direction: "credit",
      amountMinor,
      currency,
      scale,
      accountMasked,
      observedAt,
      serverAcceptedAt,
      serverSequence
    };

    let fcmStatus = null;
    if (fcmToken) {
      fcmStatus = await dispatchFcm(env, fcmToken, eventRecord);
      await env.PHASE0_DB.prepare(
        `UPDATE phase0_events SET fcm_dispatched = ?, fcm_status = ? WHERE event_id = ?`
      )
        .bind(fcmStatus >= 200 && fcmStatus < 300 ? 1 : 0, fcmStatus, eventId)
        .run();
    }

    events.push({ ...eventRecord, fcmStatus });
  }

  return jsonResponse({ variant, count: events.length, events }, 201);
}

async function dispatchFcm(env, fcmToken, eventRecord) {
  const fetchFn = env.fetchImpl ?? fetch;
  const projectId = env.FCM_PROJECT_ID;
  const accessToken = env.FCM_ACCESS_TOKEN;
  if (!projectId || !accessToken) {
    return 0;
  }

  const dataPayload =
    eventRecord.variant === "A"
      ? {
          variant: "A",
          eventId: eventRecord.eventId,
          bankLabel: eventRecord.bankLabel,
          amountMinor: eventRecord.amountMinor,
          currency: eventRecord.currency,
          scale: String(eventRecord.scale),
          accountMasked: eventRecord.accountMasked,
          observedAt: String(eventRecord.observedAt),
          serverAcceptedAt: String(eventRecord.serverAcceptedAt),
          serverSequence: String(eventRecord.serverSequence)
        }
      : {
          variant: "B",
          hintSequence: String(eventRecord.serverSequence)
        };

  const url = `https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`;
  const res = await fetchFn(url, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      message: {
        token: fcmToken,
        android: { priority: "high" },
        data: dataPayload
      }
    })
  });
  return res.status;
}

function jsonResponse(payload, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Cache-Control": "no-store"
    }
  });
}

async function handleSync(url, env) {
  const rawCursor = url.searchParams.get("cursor") ?? "0";
  const rawLimit = url.searchParams.get("limit") ?? "50";
  if (!/^\d+$/.test(rawCursor)) {
    return jsonResponse({ error: "cursor must be a non-negative integer" }, 400);
  }
  if (!/^\d+$/.test(rawLimit)) {
    return jsonResponse({ error: "limit must be a positive integer" }, 400);
  }

  const cursor = Number(rawCursor);
  const limit = Math.min(Math.max(Number(rawLimit), 1), 100);

  const [{ results }, latestRow] = await Promise.all([
    env.PHASE0_DB.prepare(
      `SELECT server_sequence, event_id, variant, bank_label, direction, amount_minor,
              currency, scale, account_masked, observed_at, server_accepted_at
       FROM phase0_events
       WHERE server_sequence > ?
       ORDER BY server_sequence ASC
       LIMIT ?`
    )
      .bind(cursor, limit + 1)
      .all(),
    env.PHASE0_DB.prepare(
      `SELECT COALESCE(MAX(server_sequence), 0) AS latest_sequence FROM phase0_events`
    ).first()
  ]);

  const hasMore = results.length > limit;
  const pageRows = hasMore ? results.slice(0, limit) : results;
  const events = pageRows.map((row) => ({
    schemaVersion: 1,
    serverSequence: row.server_sequence,
    eventId: row.event_id,
    variant: row.variant,
    bankLabel: row.bank_label,
    direction: row.direction,
    amountMinor: row.amount_minor,
    currency: row.currency,
    scale: row.scale,
    accountMasked: row.account_masked,
    observedAt: row.observed_at,
    serverAcceptedAt: row.server_accepted_at
  }));

  const nextCursor = events.length > 0 ? events[events.length - 1].serverSequence : cursor;
  return jsonResponse({
    cursor,
    nextCursor,
    latestSequence: Number(latestRow?.latest_sequence ?? 0),
    hasMore,
    events
  });
}

async function handleAck(request, env, now) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const items = Array.isArray(body?.acks) ? body.acks : [body];
  if (items.length === 0 || items.length > 50) {
    return jsonResponse({ error: "acks must contain between 1 and 50 items" }, 400);
  }

  const normalized = [];
  for (const item of items) {
    const deviceId = typeof item?.deviceId === "string" ? item.deviceId.trim() : "";
    const eventId = typeof item?.eventId === "string" ? item.eventId.trim() : "";
    if (!deviceId || !eventId || !Number.isInteger(item?.ackSentAt)) {
      return jsonResponse({ error: "deviceId, eventId, and integer ackSentAt are required" }, 400);
    }
    normalized.push({
      deviceId,
      eventId,
      fcmReceivedAt: optionalInt(item.fcmReceivedAt),
      dbPersistedAt: optionalInt(item.dbPersistedAt),
      popupShownAt: optionalInt(item.popupShownAt),
      ackSentAt: item.ackSentAt
    });
  }

  const recordedAt = now();
  const statements = [];
  for (const ack of normalized) {
    const eventRow = await env.PHASE0_DB.prepare(
      `SELECT variant FROM phase0_events WHERE event_id = ?`
    )
      .bind(ack.eventId)
      .first();
    if (!eventRow) {
      return jsonResponse({ error: `Unknown eventId: ${ack.eventId}` }, 404);
    }
    statements.push(
      env.PHASE0_DB.prepare(
        `INSERT INTO phase0_acks (
          device_id, event_id, variant, fcm_received_at, db_persisted_at,
          popup_shown_at, ack_sent_at, recorded_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT(device_id, event_id) DO UPDATE SET
          fcm_received_at = COALESCE(excluded.fcm_received_at, phase0_acks.fcm_received_at),
          db_persisted_at = COALESCE(excluded.db_persisted_at, phase0_acks.db_persisted_at),
          popup_shown_at = COALESCE(excluded.popup_shown_at, phase0_acks.popup_shown_at),
          ack_sent_at = excluded.ack_sent_at,
          recorded_at = excluded.recorded_at`
      ).bind(
        ack.deviceId,
        ack.eventId,
        eventRow.variant,
        ack.fcmReceivedAt,
        ack.dbPersistedAt,
        ack.popupShownAt,
        ack.ackSentAt,
        recordedAt
      )
    );
  }

  await env.PHASE0_DB.batch(statements);
  return jsonResponse({ status: "ok", recorded: normalized.length }, 200);
}

async function handleReport(env, now) {
  const [{ results: eventRows }, { results: ackRows }] = await Promise.all([
    env.PHASE0_DB.prepare(
      `SELECT event_id, variant, server_accepted_at, fcm_dispatched FROM phase0_events`
    ).all(),
    env.PHASE0_DB.prepare(
      `SELECT a.device_id, a.event_id, a.variant, a.fcm_received_at,
              a.db_persisted_at, a.popup_shown_at, a.ack_sent_at,
              e.server_accepted_at
       FROM phase0_acks a
       JOIN phase0_events e ON e.event_id = a.event_id`
    ).all()
  ]);

  return jsonResponse({
    generatedAt: now(),
    variants: {
      A: buildVariantReport("A", eventRows, ackRows),
      B: buildVariantReport("B", eventRows, ackRows)
    }
  });
}

function buildVariantReport(variant, eventRows, ackRows) {
  const variantEvents = eventRows.filter((row) => row.variant === variant);
  const variantAcks = ackRows.filter((row) => row.variant === variant);
  const ackedIds = new Set(variantAcks.map((row) => row.event_id));
  const triggeredCount = variantEvents.length;
  const ackedEventCount = ackedIds.size;

  return {
    triggeredCount,
    ackedEventCount,
    totalAckRecords: variantAcks.length,
    deliveryRate: triggeredCount === 0 ? 0 : Number((ackedEventCount / triggeredCount).toFixed(4)),
    latencyMs: {
      fcmReceived: computePercentiles(variantAcks, "fcm_received_at"),
      dbPersisted: computePercentiles(variantAcks, "db_persisted_at"),
      popupShown: computePercentiles(variantAcks, "popup_shown_at"),
      endToEndAck: computePercentiles(variantAcks, "ack_sent_at")
    }
  };
}

function computePercentiles(ackRows, timestampColumn) {
  const samples = ackRows
    .filter((row) => Number.isInteger(row[timestampColumn]))
    .map((row) => row[timestampColumn] - row.server_accepted_at)
    .filter((delta) => delta >= 0)
    .sort((a, b) => a - b);

  if (samples.length === 0) {
    return { count: 0, p50: null, p95: null, p99: null };
  }
  return {
    count: samples.length,
    p50: nearestRank(samples, 0.5),
    p95: nearestRank(samples, 0.95),
    p99: nearestRank(samples, 0.99)
  };
}

function nearestRank(sorted, quantile) {
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil(quantile * sorted.length) - 1));
  return sorted[index];
}

function optionalInt(value) {
  return Number.isInteger(value) ? value : null;
}
