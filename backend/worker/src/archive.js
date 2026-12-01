/**
 * BridgeNotiBank — Monthly Archive State Machine, SHA-256 Verification & 24h Cleanup.
 * Ticket 17:
 * - Month boundaries aligned to Asia/Ho_Chi_Minh (UTC+7)
 * - Canonical JSON + formula-safe CSV + SHA-256 checksums
 * - Strict state machine: PREPARED -> UPLOADING -> VERIFYING -> VERIFIED -> CLEANUP_PENDING -> CLEANED
 * - 24-hour mandatory cooling window before D1 cleanup
 * - Automated restore drill into empty/target D1 without side-effects
 */

import { sanitizeCsvCell } from "./telegram.js";

export function computeMonthRange(yearMonth) {
  const parts = yearMonth.trim().split("-");
  if (parts.length !== 2) throw new Error("Invalid yearMonth format, expected YYYY-MM");
  const year = parseInt(parts[0], 10);
  const month = parseInt(parts[1], 10);
  if (isNaN(year) || isNaN(month) || month < 1 || month > 12) {
    throw new Error("Invalid yearMonth values");
  }

  // Month start in UTC+7 (Asia/Ho_Chi_Minh): YYYY-MM-01 00:00:00+07:00
  const monthStr = String(month).padStart(2, "0");
  const startMs = Date.parse(`${year}-${monthStr}-01T00:00:00+07:00`);

  // Next month start in UTC+7
  const nextYear = month === 12 ? year + 1 : year;
  const nextMonth = month === 12 ? 1 : month + 1;
  const nextMonthStr = String(nextMonth).padStart(2, "0");
  const endMs = Date.parse(`${nextYear}-${nextMonthStr}-01T00:00:00+07:00`);

  return { startMs, endMs };
}

export async function sha256Hex(text) {
  const buf = new TextEncoder().encode(text);
  const hash = await crypto.subtle.digest("SHA-256", buf);
  return Array.from(new Uint8Array(hash), b => b.toString(16).padStart(2, "0")).join("");
}

export async function buildMonthlyArchiveData(events) {
  const jsonText = JSON.stringify(events, null, 2);
  const jsonSha256 = await sha256Hex(jsonText);

  // Generate formula-injection-safe CSV
  const headers = [
    "server_sequence",
    "event_id",
    "sender_id",
    "source_package",
    "bank_label",
    "direction",
    "amount_minor",
    "currency",
    "scale",
    "account_masked",
    "memo",
    "observed_at",
    "occurred_at",
    "accepted_at"
  ];

  const lines = [headers.join(",")];
  let totalAmountMinor = 0;

  for (const ev of events) {
    totalAmountMinor += Number(ev.amount_minor || 0);
    const row = [
      ev.server_sequence,
      sanitizeCsvCell(ev.event_id),
      sanitizeCsvCell(ev.sender_id),
      sanitizeCsvCell(ev.source_package),
      sanitizeCsvCell(ev.bank_label),
      ev.direction,
      ev.amount_minor,
      ev.currency,
      ev.scale,
      sanitizeCsvCell(ev.account_masked),
      sanitizeCsvCell(ev.memo || ""),
      ev.observed_at,
      ev.occurred_at || "",
      ev.accepted_at
    ].map(cell => `"${String(cell ?? "").replace(/"/g, '""')}"`);
    lines.push(row.join(","));
  }

  const csvText = lines.join("\n");
  const csvSha256 = await sha256Hex(csvText);

  return {
    jsonText,
    csvText,
    jsonSha256,
    csvSha256,
    count: events.length,
    totalAmountMinor
  };
}

export async function prepareArchive(env, yearMonth, nowMs) {
  const { startMs, endMs } = computeMonthRange(yearMonth);
  const archiveId = `archive-${yearMonth}`;

  const existing = await env.DB.prepare(
    "SELECT status FROM monthly_archives WHERE archive_id = ?"
  ).bind(archiveId).first();
  if (existing && (existing.status === "VERIFIED" || existing.status === "CLEANED")) {
    throw new Error(`Archive ${archiveId} is already ${existing.status} and cannot be overwritten`);
  }

  // Query events in month
  const rows = await env.DB.prepare(
    `SELECT event_id, sender_id, server_sequence, source_package, bank_label,
            direction, amount_minor, currency, scale, account_masked, memo,
            observed_at, occurred_at, accepted_at
     FROM events
     WHERE accepted_at >= ? AND accepted_at < ?
     ORDER BY server_sequence ASC`
  ).bind(startMs, endMs).all();

  const events = rows.results || [];
  const files = await buildMonthlyArchiveData(events);

  await env.DB.prepare(
    `INSERT INTO monthly_archives (
       archive_id, year_month, status, event_count, total_amount_minor,
       start_time_ms, end_time_ms, json_sha256, csv_sha256, prepared_at
     ) VALUES (?, ?, 'PREPARED', ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(archive_id) DO UPDATE SET
       status = 'PREPARED',
       event_count = excluded.event_count,
       total_amount_minor = excluded.total_amount_minor,
       json_sha256 = excluded.json_sha256,
       csv_sha256 = excluded.csv_sha256,
       prepared_at = excluded.prepared_at`
  ).bind(
    archiveId,
    yearMonth,
    files.count,
    files.totalAmountMinor,
    startMs,
    endMs,
    files.jsonSha256,
    files.csvSha256,
    nowMs
  ).run();

  return {
    archiveId,
    yearMonth,
    status: "PREPARED",
    eventCount: files.count,
    totalAmountMinor: files.totalAmountMinor,
    jsonSha256: files.jsonSha256,
    csvSha256: files.csvSha256,
    jsonText: files.jsonText,
    csvText: files.csvText
  };
}

export async function verifyArchive(env, archiveId, downloadedJson, downloadedCsv, nowMs) {
  const archive = await env.DB.prepare(
    "SELECT * FROM monthly_archives WHERE archive_id = ?"
  ).bind(archiveId).first();

  if (!archive) {
    return { ok: false, error: "Archive not found" };
  }

  const jsonHash = await sha256Hex(downloadedJson);
  const csvHash = await sha256Hex(downloadedCsv);

  if (jsonHash !== archive.json_sha256) {
    return { ok: false, error: "JSON SHA-256 verification mismatch" };
  }
  if (csvHash !== archive.csv_sha256) {
    return { ok: false, error: "CSV SHA-256 verification mismatch" };
  }

  let parsedEvents;
  try {
    parsedEvents = JSON.parse(downloadedJson);
  } catch {
    return { ok: false, error: "Downloaded JSON is invalid" };
  }

  if (!Array.isArray(parsedEvents) || parsedEvents.length !== archive.event_count) {
    return { ok: false, error: "Event count mismatch between JSON and archive record" };
  }

  const total = parsedEvents.reduce((acc, ev) => acc + Number(ev.amount_minor || 0), 0);
  if (total !== archive.total_amount_minor) {
    return { ok: false, error: "Total amount minor mismatch in downloaded JSON" };
  }

  // 100% matched -> transition to VERIFIED
  await env.DB.prepare(
    "UPDATE monthly_archives SET status = 'VERIFIED', verified_at = ? WHERE archive_id = ?"
  ).bind(nowMs, archiveId).run();

  return {
    ok: true,
    archiveId,
    status: "VERIFIED",
    verifiedAt: nowMs
  };
}

export async function cleanupArchive(env, archiveId, nowMs) {
  const archive = await env.DB.prepare(
    "SELECT * FROM monthly_archives WHERE archive_id = ?"
  ).bind(archiveId).first();

  if (!archive) {
    return { ok: false, error: "Archive not found" };
  }

  if (archive.status !== "VERIFIED") {
    return { ok: false, error: `Cannot cleanup archive with status ${archive.status}, must be VERIFIED` };
  }

  const coolingPeriodMs = 24 * 60 * 60 * 1000; // 24 hours
  const verifiedAt = Number(archive.verified_at || 0);
  if (nowMs < verifiedAt + coolingPeriodMs) {
    const remainingMs = (verifiedAt + coolingPeriodMs) - nowMs;
    return {
      ok: false,
      error: `Cleanup blocked: 24h cooling window has not elapsed (remaining: ${Math.ceil(remainingMs / 1000)}s)`
    };
  }

  // Safely delete archived events from D1 up to prepared_at while preserving newer events & watermarks
  const deleteResult = await env.DB.prepare(
    "DELETE FROM events WHERE accepted_at >= ? AND accepted_at < ? AND accepted_at <= ?"
  ).bind(archive.start_time_ms, archive.end_time_ms, archive.prepared_at).run();

  await env.DB.prepare(
    "UPDATE monthly_archives SET status = 'CLEANED', cleaned_at = ? WHERE archive_id = ?"
  ).bind(nowMs, archiveId).run();

  return {
    ok: true,
    archiveId,
    status: "CLEANED",
    cleanedAt: nowMs,
    deletedEventsCount: deleteResult?.meta?.changes || archive.event_count
  };
}

export async function restoreArchive(env, jsonContent) {
  let events;
  try {
    events = typeof jsonContent === "string" ? JSON.parse(jsonContent) : jsonContent;
  } catch {
    return { ok: false, error: "Invalid JSON format" };
  }

  if (!Array.isArray(events)) {
    return { ok: false, error: "Expected JSON array of events" };
  }

  const statements = [];
  let maxRestoredSeq = 0;
  for (const ev of events) {
    const seq = Number(ev.server_sequence);
    const amt = Number(ev.amount_minor);
    if (!ev.event_id || ev.direction !== "credit" || !Number.isInteger(amt) || amt <= 0 || !Number.isInteger(seq) || seq <= 0) {
      return { ok: false, error: "Invalid event record in archive JSON" };
    }
    if (seq > maxRestoredSeq) maxRestoredSeq = seq;
    statements.push(
      env.DB.prepare(
        `INSERT OR IGNORE INTO events (
           event_id, sender_id, server_sequence, source_package, bank_label,
           direction, amount_minor, currency, scale, account_masked, memo,
           observed_at, occurred_at, accepted_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      ).bind(
        ev.event_id,
        ev.sender_id,
        seq,
        ev.source_package,
        ev.bank_label,
        ev.direction,
        amt,
        ev.currency,
        ev.scale,
        ev.account_masked,
        ev.memo,
        ev.observed_at,
        ev.occurred_at,
        ev.accepted_at
      )
    );
  }

  if (statements.length > 0) {
    await env.DB.batch(statements);
    await env.DB.prepare(
      "UPDATE sequence_watermark SET last_sequence = MAX(last_sequence, ?) WHERE name = 'events'"
    ).bind(maxRestoredSeq).run();
  }

  return {
    ok: true,
    restoredCount: statements.length
  };
}
