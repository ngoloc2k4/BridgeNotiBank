import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { createSqliteD1Adapter } from "./d1-adapter.js";
import worker from "../src/worker.js";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const schemaSql = fs.readFileSync(
  path.join(__dirname, "../migrations/0001_initial_schema.sql"),
  "utf8"
);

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
