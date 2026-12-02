import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { createSqliteD1Adapter } from "./d1-adapter.js";
import worker from "../src/worker.js";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const migrationsDir = path.join(__dirname, "../migrations");
const schemaSql = fs
  .readdirSync(migrationsDir)
  .filter(f => f.endsWith(".sql"))
  .sort()
  .map(f => fs.readFileSync(path.join(migrationsDir, f), "utf8"))
  .join("\n\n");

function makeEnv(overrides = {}) {
  const db = createSqliteD1Adapter(schemaSql);
  let currentTime = 1700000000000;
  return {
    DB: db,
    OWNER_ADMIN_SECRET: "test-admin-secret-xyz",
    FCM_ACCESS_TOKEN: "mock-fcm-token",
    FCM_PROJECT_ID: "test-fcm-project",
    now: () => currentTime,
    advanceTime: (ms) => { currentTime += ms; },
    setTime: (ms) => { currentTime = ms; },
    ...overrides
  };
}

test("Slice 1: Health Check is public and responds with healthy status", async () => {
  const env = makeEnv();
  const req = new Request("https://worker.local/health", { method: "GET" });
  const res = await worker.fetch(req, env);
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.equal(data.status, "healthy");
  assert.equal(data.timestamp, 1700000000000);

  // Also verify /api/v1/health alias
  const reqV1 = new Request("https://worker.local/api/v1/health", { method: "GET" });
  const resV1 = await worker.fetch(reqV1, env);
  assert.equal(resV1.status, 200);
  const dataV1 = await resV1.json();
  assert.equal(dataV1.status, "healthy");
});

test("Slice 2: Owner Bootstrap requires valid OWNER_ADMIN_SECRET (no TOFU)", async () => {
  const env = makeEnv();

  // 1. Missing secret -> 401
  const reqNoSecret = new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ deviceId: "sender-1", name: "Shop Sender" })
  });
  const resNoSecret = await worker.fetch(reqNoSecret, env);
  assert.equal(resNoSecret.status, 401);

  // 2. Wrong secret -> 401
  const reqWrongSecret = new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Owner-Secret": "wrong-secret"
    },
    body: JSON.stringify({ deviceId: "sender-1", name: "Shop Sender" })
  });
  const resWrongSecret = await worker.fetch(reqWrongSecret, env);
  assert.equal(resWrongSecret.status, 401);

  // 3. Valid secret via X-Owner-Secret -> 200 with ownerToken
  const reqValid = new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Owner-Secret": "test-admin-secret-xyz"
    },
    body: JSON.stringify({ deviceId: "sender-1", name: "Shop Sender" })
  });
  const resValid = await worker.fetch(reqValid, env);
  assert.equal(resValid.status, 200);
  const data = await resValid.json();
  assert.equal(data.success, true);
  assert.equal(data.role, "OWNER");
  assert.equal(data.deviceId, "sender-1");
  assert.ok(typeof data.ownerToken === "string" && data.ownerToken.length > 20);

  // 4. Verify ownerToken authenticates on protected endpoints
  const testReq = new Request("https://worker.local/api/v1/devices", {
    headers: { "Authorization": `Bearer ${data.ownerToken}` }
  });
  const testRes = await worker.fetch(testReq, env);
  assert.equal(testRes.status, 200);
});

test("Slice 3: Pairing Protocol (generate, request, approve, poll, revoke)", async () => {
  const env = makeEnv();

  // 1. Bootstrap Owner
  const bReq = new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Owner-Secret": "test-admin-secret-xyz"
    },
    body: JSON.stringify({ deviceId: "owner-device-1", name: "Owner Pixel" })
  });
  const bRes = await worker.fetch(bReq, env);
  const { ownerToken } = await bRes.json();

  // 2. Owner generates 6-digit pairing code
  const genReq = new Request("https://worker.local/api/v1/pairing/generate", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}` }
  });
  const genRes = await worker.fetch(genReq, env);
  assert.equal(genRes.status, 201);
  const { code, expiresAt } = await genRes.json();
  assert.equal(code.length, 6);
  assert.equal(expiresAt, 1700000000000 + 600000);

  // 3. POS Device submits pairing request with code
  const submitReq = new Request("https://worker.local/api/v1/pairing/request", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      code,
      deviceId: "pos-term-7",
      name: "Cashier Counter 1",
      role: "POS"
    })
  });
  const submitRes = await worker.fetch(submitReq, env);
  assert.equal(submitRes.status, 200);

  // 4. Device polls before approval -> PENDING
  const pollBeforeReq = new Request(`https://worker.local/api/v1/pairing/poll?code=${code}&deviceId=pos-term-7`);
  const pollBeforeRes = await worker.fetch(pollBeforeReq, env);
  assert.equal(pollBeforeRes.status, 200);
  assert.equal((await pollBeforeRes.json()).status, "PENDING");

  // 5. Owner checks pending list
  const pendingReq = new Request("https://worker.local/api/v1/pairing/pending", {
    headers: { "Authorization": `Bearer ${ownerToken}` }
  });
  const pendingRes = await worker.fetch(pendingReq, env);
  const pendingData = await pendingRes.json();
  assert.equal(pendingData.pending.length, 1);
  assert.equal(pendingData.pending[0].deviceId, "pos-term-7");
  assert.equal(pendingData.pending[0].role, "POS");

  // 6. Owner approves request
  const approveReq = new Request("https://worker.local/api/v1/pairing/approve", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ code, deviceId: "pos-term-7" })
  });
  const approveRes = await worker.fetch(approveReq, env);
  assert.equal(approveRes.status, 200);

  // 7. Device polls and retrieves one-time credential
  const pollAfterReq = new Request(`https://worker.local/api/v1/pairing/poll?code=${code}&deviceId=pos-term-7`);
  const pollAfterRes = await worker.fetch(pollAfterReq, env);
  assert.equal(pollAfterRes.status, 200);
  const pollData = await pollAfterRes.json();
  assert.equal(pollData.status, "APPROVED");
  assert.equal(pollData.role, "POS");
  assert.ok(typeof pollData.deviceToken === "string" && pollData.deviceToken.length > 20);

  const deviceToken = pollData.deviceToken;

  // 8. Subsequent poll returns USED (one-time token burned)
  const pollUsedRes = await worker.fetch(pollAfterReq, env);
  assert.equal((await pollUsedRes.json()).status, "USED");

  // 9. Device can sync using deviceToken
  const syncReq = new Request("https://worker.local/api/v1/sync?cursor=0", {
    headers: { "Authorization": `Bearer ${deviceToken}` }
  });
  const syncRes = await worker.fetch(syncReq, env);
  assert.equal(syncRes.status, 200);

  // 10. Owner revokes device -> immediate 401 on next sync
  const revokeReq = new Request("https://worker.local/api/v1/devices/revoke", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ deviceId: "pos-term-7" })
  });
  const revokeRes = await worker.fetch(revokeReq, env);
  assert.equal(revokeRes.status, 200);

  const syncRevokedRes = await worker.fetch(syncReq, env);
  assert.equal(syncRevokedRes.status, 401);
});

test("Slice 4: Idempotent Event Ingest, Monotonic Sequence & Cursor Sync", async () => {
  const env = makeEnv();

  // Bootstrap Owner
  const bRes = await worker.fetch(new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Owner-Secret": "test-admin-secret-xyz"
    },
    body: JSON.stringify({ deviceId: "sender-main", name: "Sender Main" })
  }), env);
  const { ownerToken } = await bRes.json();

  // 1. Rejects debit or negative amount
  const debitReq = new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      eventId: "evt-debit-1",
      sourcePackage: "com.tpbank",
      bankLabel: "TPBank",
      direction: "debit",
      amountMinor: 50000,
      observedAt: 1700000001000
    })
  });
  const debitRes = await worker.fetch(debitReq, env);
  assert.equal(debitRes.status, 400);

  // 2. Ingest first valid credit event -> sequence 1
  const ev1Req = new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      eventId: "evt-credit-101",
      sourcePackage: "com.tpbank",
      bankLabel: "TPBank",
      direction: "credit",
      amountMinor: 150000,
      currency: "VND",
      scale: 0,
      accountMasked: "***1234",
      memo: "Tien com trua",
      observedAt: 1700000001000
    })
  });
  const ev1Res = await worker.fetch(ev1Req, env);
  assert.equal(ev1Res.status, 201);
  const ev1Data = await ev1Res.json();
  assert.equal(ev1Data.serverSequence, 1);
  assert.equal(ev1Data.duplicate, false);

  // 3. Resubmit exact same eventId -> Idempotent duplicate: returns sequence 1 without error
  const ev1DupReq = new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      eventId: "evt-credit-101",
      sourcePackage: "com.tpbank",
      bankLabel: "TPBank",
      direction: "credit",
      amountMinor: 150000,
      currency: "VND",
      scale: 0,
      accountMasked: "***1234",
      memo: "Tien com trua",
      observedAt: 1700000001000
    })
  });
  const ev1DupRes = await worker.fetch(ev1DupReq, env);
  assert.equal(ev1DupRes.status, 200);
  const ev1DupData = await ev1DupRes.json();
  assert.equal(ev1DupData.serverSequence, 1);
  assert.equal(ev1DupData.duplicate, true);

  // 4. Ingest second distinct event -> sequence 2 (gap-free)
  const ev2Req = new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      eventId: "evt-credit-102",
      sourcePackage: "com.VCB",
      bankLabel: "VietcomBank",
      direction: "credit",
      amountMinor: 500000,
      currency: "VND",
      scale: 0,
      accountMasked: "***5678",
      observedAt: 1700000002000
    })
  });
  const ev2Res = await worker.fetch(ev2Req, env);
  assert.equal(ev2Res.status, 201);
  const ev2Data = await ev2Res.json();
  assert.equal(ev2Data.serverSequence, 2);

  // 5. Cursor replay:
  // cursor=0 returns both events in order
  const sync0 = await (await worker.fetch(new Request("https://worker.local/api/v1/sync?cursor=0", {
    headers: { "Authorization": `Bearer ${ownerToken}` }
  }), env)).json();
  assert.equal(sync0.count, 2);
  assert.equal(sync0.events[0].eventId, "evt-credit-101");
  assert.equal(sync0.events[1].eventId, "evt-credit-102");

  // cursor=1 returns only event 2
  const sync1 = await (await worker.fetch(new Request("https://worker.local/api/v1/sync?cursor=1", {
    headers: { "Authorization": `Bearer ${ownerToken}` }
  }), env)).json();
  assert.equal(sync1.count, 1);
  assert.equal(sync1.events[0].eventId, "evt-credit-102");
});

test("Slice 5: Per-Device ACK telemetry is recorded idempotently", async () => {
  const env = makeEnv();

  // Bootstrap owner and ingest an event
  const bRes = await worker.fetch(new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Owner-Secret": "test-admin-secret-xyz"
    },
    body: JSON.stringify({ deviceId: "sender-1", name: "Sender" })
  }), env);
  const { ownerToken } = await bRes.json();

  // Send event
  await worker.fetch(new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      eventId: "evt-ack-test-1",
      sourcePackage: "com.tpbank",
      bankLabel: "TPBank",
      direction: "credit",
      amountMinor: 200000,
      observedAt: 1700000001000
    })
  }), env);

  // Send ACK telemetry
  const ackReq = new Request("https://worker.local/api/v1/ack", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify([{
      eventId: "evt-ack-test-1",
      serverSequence: 1,
      fcmReceivedAt: 1700000001050,
      dbPersistedAt: 1700000001080,
      popupShownAt: 1700000001100,
      ackSentAt: 1700000001120
    }])
  });

  const ackRes = await worker.fetch(ackReq, env);
  assert.equal(ackRes.status, 200);
  const ackData = await ackRes.json();
  assert.equal(ackData.ackedCount, 1);
});

test("Slice 6: Telegram Routing Fallback & Error Isolation (Ticket 16)", async () => {
  const env = makeEnv();

  // 1. Bootstrap Owner
  const bRes = await worker.fetch(new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Owner-Secret": "test-admin-secret-xyz"
    },
    body: JSON.stringify({ deviceId: "sender-tg", name: "Sender TG" })
  }), env);
  const { ownerToken } = await bRes.json();

  // 2. Reject config missing mandatory targetUserId
  const noTargetRes = await worker.fetch(new Request("https://worker.local/api/v1/telegram/config", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ botToken: "123:ABC", groupId: "-100123" })
  }), env);
  assert.equal(noTargetRes.status, 400);

  // 3. Save valid configuration
  const saveRes = await worker.fetch(new Request("https://worker.local/api/v1/telegram/config", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      botToken: "123:ABC",
      targetUserId: "998877",
      groupId: "-100123456",
      topicId: "42"
    })
  }), env);
  assert.equal(saveRes.status, 200);

  // 4. View config
  const viewRes = await worker.fetch(new Request("https://worker.local/api/v1/telegram/config", {
    headers: { "Authorization": `Bearer ${ownerToken}` }
  }), env);
  const viewData = await viewRes.json();
  assert.equal(viewData.targetUserId, "998877");
  assert.equal(viewData.groupId, "-100123456");
  assert.equal(viewData.topicId, "42");

  // 5. Unit test routing fallback logic directly
  const { sendTelegramWithFallback } = await import("../src/telegram.js");

  // Scenario A: Topic succeeds
  const mockFetchSuccess = async () => ({ ok: true });
  const routeA = await sendTelegramWithFallback({
    botToken: "tok",
    targetUserId: "u1",
    groupId: "g1",
    topicId: "42",
    text: "hello",
    fetchFn: mockFetchSuccess
  });
  assert.equal(routeA.ok, true);
  assert.equal(routeA.channel, "topic");

  // Scenario B: Topic fails -> falls back to Group
  const mockFetchTopicFails = async (url, opts) => {
    const body = JSON.parse(opts.body);
    if (body.message_thread_id != null) return { ok: false, status: 400 };
    return { ok: true };
  };
  const routeB = await sendTelegramWithFallback({
    botToken: "tok",
    targetUserId: "u1",
    groupId: "g1",
    topicId: "42",
    text: "hello",
    fetchFn: mockFetchTopicFails
  });
  assert.equal(routeB.ok, true);
  assert.equal(routeB.channel, "group");

  // Scenario C: Group fails -> falls back to User DM
  const mockFetchGroupFails = async (url, opts) => {
    const body = JSON.parse(opts.body);
    if (body.chat_id === "g1") return { ok: false, status: 403 };
    return { ok: true };
  };
  const routeC = await sendTelegramWithFallback({
    botToken: "tok",
    targetUserId: "u1",
    groupId: "g1",
    text: "hello",
    fetchFn: mockFetchGroupFails
  });
  assert.equal(routeC.ok, true);
  assert.equal(routeC.channel, "user_dm");

  // 6. Error Isolation: Event ingestion succeeds even when Telegram dispatch throws
  env.fetch = async () => { throw new Error("Telegram API Network Outage"); };
  const evRes = await worker.fetch(new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      eventId: "evt-tg-iso-1",
      sourcePackage: "com.tpbank",
      bankLabel: "TPBank",
      direction: "credit",
      amountMinor: 300000,
      observedAt: 1700000001000
    })
  }), env);
  assert.equal(evRes.status, 201);
  const evData = await evRes.json();
  assert.equal(evData.eventId, "evt-tg-iso-1");
});

test("Slice 7: Monthly Archive State Machine, SHA-256 Verify, 24h Cleanup & Restore Drill (Ticket 17)", async () => {
  const env = makeEnv();

  // Bootstrap owner
  const bRes = await worker.fetch(new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Owner-Secret": "test-admin-secret-xyz"
    },
    body: JSON.stringify({ deviceId: "sender-arch", name: "Sender Arch" })
  }), env);
  const { ownerToken } = await bRes.json();

  // Ingest events in October 2026 (Asia/Ho_Chi_Minh: 2026-10-01 to 2026-11-01)
  // 2026-10-15 12:00:00+07:00 is within October 2026
  const octTime = Date.parse("2026-10-15T12:00:00+07:00");
  env.setTime(octTime);

  await worker.fetch(new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      eventId: "evt-oct-1",
      sourcePackage: "com.tpbank",
      bankLabel: "TPBank",
      direction: "credit",
      amountMinor: 100000,
      memo: "=SUM(1,2)", // Formula injection probe
      observedAt: octTime
    })
  }), env);

  await worker.fetch(new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      eventId: "evt-oct-2",
      sourcePackage: "com.vcb",
      bankLabel: "Vietcombank",
      direction: "credit",
      amountMinor: 250000,
      memo: "Tien com trua",
      observedAt: octTime + 1000
    })
  }), env);

  // 1. Prepare Archive for "2026-10"
  const prepRes = await worker.fetch(new Request("https://worker.local/api/v1/archive/prepare", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ yearMonth: "2026-10" })
  }), env);
  assert.equal(prepRes.status, 200);
  const prepData = await prepRes.json();
  assert.equal(prepData.status, "PREPARED");
  assert.equal(prepData.eventCount, 2);
  assert.equal(prepData.totalAmountMinor, 350000);
  assert.ok(prepData.jsonSha256 && prepData.csvSha256);

  // Verify formula injection protection in CSV: "=SUM(1,2)" must be escaped as "'=SUM(1,2)"
  assert.ok(prepData.csvText.includes("''=SUM(1,2)") || prepData.csvText.includes("'=SUM(1,2)"));

  // 2. Verify Archive with matching downloaded content
  const verifyRes = await worker.fetch(new Request("https://worker.local/api/v1/archive/verify", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      archiveId: prepData.archiveId,
      downloadedJson: prepData.jsonText,
      downloadedCsv: prepData.csvText
    })
  }), env);
  assert.equal(verifyRes.status, 200);
  const verifyData = await verifyRes.json();
  assert.equal(verifyData.status, "VERIFIED");

  // 3. Attempt immediate cleanup -> BLOCKED by 24h cooling window!
  const earlyCleanRes = await worker.fetch(new Request("https://worker.local/api/v1/archive/cleanup", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ archiveId: prepData.archiveId })
  }), env);
  assert.equal(earlyCleanRes.status, 400);
  assert.ok((await earlyCleanRes.json()).error.includes("24h cooling window"));

  // 4. Advance time by 24 hours + 1 second -> Cleanup SUCCEEDS
  env.advanceTime(24 * 3600 * 1000 + 1000);
  const cleanRes = await worker.fetch(new Request("https://worker.local/api/v1/archive/cleanup", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ archiveId: prepData.archiveId })
  }), env);
  assert.equal(cleanRes.status, 200);
  const cleanData = await cleanRes.json();
  assert.equal(cleanData.status, "CLEANED");

  // Verify October events are purged from D1 events table
  const checkSync = await worker.fetch(new Request("https://worker.local/api/v1/sync?cursor=0", {
    headers: { "Authorization": `Bearer ${ownerToken}` }
  }), env);
  assert.equal((await checkSync.json()).count, 0);

  // 5. Automated Restore Drill into D1
  const restoreRes = await worker.fetch(new Request("https://worker.local/api/v1/archive/restore", {
    method: "POST",
    headers: {
      "Authorization": `Bearer ${ownerToken}`,
      "Content-Type": "application/json"
    },
    body: JSON.stringify({ jsonContent: prepData.jsonText })
  }), env);
  assert.equal(restoreRes.status, 200);
  const restoreData = await restoreRes.json();
  assert.equal(restoreData.restoredCount, 2);

  // Verify events restored and queryable via cursor sync
  const checkRestored = await worker.fetch(new Request("https://worker.local/api/v1/sync?cursor=0", {
    headers: { "Authorization": `Bearer ${ownerToken}` }
  }), env);
  const restoredEvents = (await checkRestored.json()).events;
  assert.equal(restoredEvents.length, 2);
  assert.equal(restoredEvents[0].eventId, "evt-oct-1");
  assert.equal(restoredEvents[1].eventId, "evt-oct-2");
});

test("Slice 8: Rate limiting (429), FCM token registration & Variant A FCM payload", async () => {
  const fcmCalls = [];
  const env = makeEnv({
    fetch: async (url, init) => {
      fcmCalls.push({ url, body: JSON.parse(init.body) });
      return new Response(JSON.stringify({ name: "projects/test/messages/1" }), { status: 200 });
    }
  });

  // 1. Rate limiting on /api/v1/pairing/request (limit 15/min/IP)
  for (let i = 0; i < 15; i++) {
    const r = await worker.fetch(new Request("https://worker.local/api/v1/pairing/request", {
      method: "POST",
      headers: { "Content-Type": "application/json", "CF-Connecting-IP": "1.2.3.4" },
      body: JSON.stringify({ code: "000000", deviceId: "dev-1", role: "RECEIVER" })
    }), env);
    assert.equal(r.status, 400);
  }
  const blocked = await worker.fetch(new Request("https://worker.local/api/v1/pairing/request", {
    method: "POST",
    headers: { "Content-Type": "application/json", "CF-Connecting-IP": "1.2.3.4" },
    body: JSON.stringify({ code: "000000", deviceId: "dev-1", role: "RECEIVER" })
  }), env);
  assert.equal(blocked.status, 429);

  // 2. Pair a receiver and register its FCM token
  const bRes = await worker.fetch(new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Owner-Secret": "test-admin-secret-xyz" },
    body: JSON.stringify({ deviceId: "owner-1", name: "Owner" })
  }), env);
  const { ownerToken } = await bRes.json();

  const genRes = await worker.fetch(new Request("https://worker.local/api/v1/pairing/generate", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}` }
  }), env);
  const { code } = await genRes.json();

  await worker.fetch(new Request("https://worker.local/api/v1/pairing/request", {
    method: "POST",
    headers: { "Content-Type": "application/json", "CF-Connecting-IP": "5.6.7.8" },
    body: JSON.stringify({ code, deviceId: "recv-fcm-1", name: "Receiver", role: "RECEIVER" })
  }), env);

  await worker.fetch(new Request("https://worker.local/api/v1/pairing/approve", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({ code, deviceId: "recv-fcm-1" })
  }), env);

  const pollRes = await worker.fetch(new Request(`https://worker.local/api/v1/pairing/poll?code=${code}&deviceId=recv-fcm-1`), env);
  const { deviceToken } = await pollRes.json();

  const fcmRegRes = await worker.fetch(new Request("https://worker.local/api/v1/devices/fcm-token", {
    method: "POST",
    headers: { "Authorization": `Bearer ${deviceToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({ fcmToken: "fcm-tok-abc-123" })
  }), env);
  assert.equal(fcmRegRes.status, 200);

  // 3. Ingest event and verify FCM Variant A payload fields
  const ingestRes = await worker.fetch(new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      eventId: "evt-fcm-var-a",
      sourcePackage: "com.VCB",
      bankLabel: "Vietcombank",
      direction: "credit",
      amountMinor: 320000,
      observedAt: 1700000005000,
      skipTelegram: true
    })
  }), env);
  assert.equal(ingestRes.status, 201);
  assert.equal(fcmCalls.length, 1);
  const data = fcmCalls[0].body.message.data;
  assert.equal(data.variant, "A");
  assert.equal(data.direction, "credit");
  assert.equal(data.eventId, "evt-fcm-var-a");
  assert.equal(data.amountMinor, "320000");
  assert.equal(data.observedAt, "1700000005000");
  assert.ok(data.serverAcceptedAt);
});

test("Slice 9: FCM Service Account OAuth2 JWT minting, caching & 410 token cleanup", async () => {
  const { generateKeyPairSync } = await import("node:crypto");
  const { privateKey } = generateKeyPairSync("rsa", {
    modulusLength: 2048,
    privateKeyEncoding: { type: "pkcs8", format: "pem" },
    publicKeyEncoding: { type: "spki", format: "pem" }
  });

  const oauthCalls = [];
  const fcmCalls = [];
  let fcmNextStatus = 200;

  const env = makeEnv({
    FCM_ACCESS_TOKEN: undefined,
    FCM_PROJECT_ID: undefined,
    FCM_SERVICE_ACCOUNT_JSON: JSON.stringify({
      project_id: "bnb-prod-proj",
      client_email: "fcm@bnb-prod-proj.iam.gserviceaccount.com",
      private_key: privateKey,
      token_uri: "https://oauth2.test/token"
    }),
    fetch: async (url, init) => {
      if (url === "https://oauth2.test/token") {
        oauthCalls.push({ url, body: init.body });
        return new Response(JSON.stringify({ access_token: "minted-oauth-tok-1", expires_in: 3600 }), { status: 200 });
      }
      fcmCalls.push({ url, headers: init.headers, body: JSON.parse(init.body) });
      return new Response(JSON.stringify({}), { status: fcmNextStatus });
    }
  });

  const bRes = await worker.fetch(new Request("https://worker.local/api/v1/owner/bootstrap", {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Owner-Secret": "test-admin-secret-xyz" },
    body: JSON.stringify({ deviceId: "owner-sa", name: "Owner" })
  }), env);
  const { ownerToken } = await bRes.json();

  const genRes = await worker.fetch(new Request("https://worker.local/api/v1/pairing/generate", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}` }
  }), env);
  const { code } = await genRes.json();

  await worker.fetch(new Request("https://worker.local/api/v1/pairing/request", {
    method: "POST",
    headers: { "Content-Type": "application/json", "CF-Connecting-IP": "9.9.9.9" },
    body: JSON.stringify({ code, deviceId: "recv-sa-1", name: "Receiver", role: "RECEIVER" })
  }), env);
  await worker.fetch(new Request("https://worker.local/api/v1/pairing/approve", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({ code, deviceId: "recv-sa-1" })
  }), env);
  const pollRes = await worker.fetch(new Request(`https://worker.local/api/v1/pairing/poll?code=${code}&deviceId=recv-sa-1`), env);
  const { deviceToken } = await pollRes.json();

  await worker.fetch(new Request("https://worker.local/api/v1/devices/fcm-token", {
    method: "POST",
    headers: { "Authorization": `Bearer ${deviceToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({ fcmToken: "stale-fcm-tok-999" })
  }), env);

  // 1st ingest: mints OAuth token + sends FCM to bnb-prod-proj
  const r1 = await worker.fetch(new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      eventId: "evt-sa-1",
      sourcePackage: "com.VCB",
      bankLabel: "Vietcombank",
      direction: "credit",
      amountMinor: 100000,
      observedAt: 1700000010000,
      skipTelegram: true
    })
  }), env);
  assert.equal(r1.status, 201);
  assert.equal(oauthCalls.length, 1);
  assert.match(oauthCalls[0].body, /grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=/);
  assert.equal(fcmCalls.length, 1);
  assert.equal(fcmCalls[0].url, "https://fcm.googleapis.com/v1/projects/bnb-prod-proj/messages:send");
  assert.equal(fcmCalls[0].headers.Authorization, "Bearer minted-oauth-tok-1");

  // 2nd ingest: reuses cached OAuth token; FCM returns 410 -> clears fcm_token in D1
  fcmNextStatus = 410;
  const r2 = await worker.fetch(new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      eventId: "evt-sa-2",
      sourcePackage: "com.VCB",
      bankLabel: "Vietcombank",
      direction: "credit",
      amountMinor: 200000,
      observedAt: 1700000020000,
      skipTelegram: true
    })
  }), env);
  assert.equal(r2.status, 201);
  assert.equal(oauthCalls.length, 1);
  assert.equal(fcmCalls.length, 2);

  // 3rd ingest: stale token was cleared, so 0 new FCM calls
  const r3 = await worker.fetch(new Request("https://worker.local/api/v1/events", {
    method: "POST",
    headers: { "Authorization": `Bearer ${ownerToken}`, "Content-Type": "application/json" },
    body: JSON.stringify({
      eventId: "evt-sa-3",
      sourcePackage: "com.VCB",
      bankLabel: "Vietcombank",
      direction: "credit",
      amountMinor: 300000,
      observedAt: 1700000030000,
      skipTelegram: true
    })
  }), env);
  assert.equal(r3.status, 201);
  assert.equal(fcmCalls.length, 2);
});
