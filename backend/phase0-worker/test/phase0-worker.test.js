import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { createSqliteD1Adapter } from "./d1-adapter.js";
import worker from "../src/worker.js";

const __dirname = dirname(fileURLToPath(import.meta.url));
const SCHEMA_SQL = readFileSync(join(__dirname, "../migrations/0001_phase0.sql"), "utf8");

function makeTestEnv({ clockNow = 1700000000000, fcmCalls = [], fcmOk = true } = {}) {
  const db = createSqliteD1Adapter(SCHEMA_SQL);
  let now = clockNow;
  return {
    db,
    advanceTime(ms) {
      now += ms;
      return now;
    },
    env: {
      PHASE0_DB: db,
      PHASE0_TEST_TOKEN: "phase0-secret-token",
      FCM_PROJECT_ID: "bridgenotibank-test",
      FCM_ACCESS_TOKEN: "fcm-oauth-token",
      now: () => now,
      fetchImpl: async (url, init) => {
        const body = JSON.parse(init.body);
        fcmCalls.push({ url, headers: init.headers, body });
        return new Response(JSON.stringify({ name: "projects/test/messages/1" }), {
          status: fcmOk ? 200 : 502,
          headers: { "Content-Type": "application/json" }
        });
      }
    }
  };
}

function authedRequest(path, { method = "GET", body, token = "phase0-secret-token" } = {}) {
  const headers = { "Content-Type": "application/json" };
  if (token !== null) {
    headers["Authorization"] = `Bearer ${token}`;
  }
  return new Request(`https://phase0.bridgenotibank.test${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined
  });
}

test("Slice 1: rejects unauthenticated requests fail-closed while /health stays open", async () => {
  const { env, db } = makeTestEnv();
  try {
    const healthRes = await worker.fetch(new Request("https://phase0.bridgenotibank.test/health"), env);
    assert.equal(healthRes.status, 200);

    const noAuth = await worker.fetch(authedRequest("/phase0/report", { token: null }), env);
    assert.equal(noAuth.status, 401);

    const badAuth = await worker.fetch(authedRequest("/phase0/trigger", { method: "POST", body: {}, token: "wrong" }), env);
    assert.equal(badAuth.status, 401);
  } finally {
    db.close();
  }
});

test("Slice 1: POST /phase0/trigger Variant A persists synthetic burst and dispatches FCM minimal Event data", async () => {
  const fcmCalls = [];
  const { env, db } = makeTestEnv({ clockNow: 1700000001000, fcmCalls });
  try {
    const res = await worker.fetch(
      authedRequest("/phase0/trigger", {
        method: "POST",
        body: {
          variant: "A",
          count: 3,
          fcmToken: "pos-fcm-token-1",
          amountMinor: "150000",
          bankLabel: "TPBank"
        }
      }),
      env
    );
    assert.equal(res.status, 201);
    const data = await res.json();
    assert.equal(data.variant, "A");
    assert.equal(data.count, 3);
    assert.deepEqual(
      data.events.map((e) => e.serverSequence),
      [1, 2, 3]
    );
    assert.equal(data.events[0].direction, "credit");
    assert.equal(data.events[0].amountMinor, "150000");
    assert.equal(data.events[0].serverAcceptedAt, 1700000001000);

    assert.equal(fcmCalls.length, 3);
    const firstMsg = fcmCalls[0].body.message;
    assert.equal(firstMsg.token, "pos-fcm-token-1");
    assert.equal(firstMsg.android.priority, "high");
    assert.equal(firstMsg.data.variant, "A");
    assert.equal(firstMsg.data.bankLabel, "TPBank");
    assert.equal(firstMsg.data.amountMinor, "150000");
    assert.equal(firstMsg.data.serverSequence, "1");
    assert.ok(firstMsg.data.eventId);
    assert.ok(firstMsg.data.observedAt);
  } finally {
    db.close();
  }
});

test("Slice 2: POST /phase0/trigger Variant B sends signal-only FCM and GET /phase0/sync replays by cursor", async () => {
  const fcmCalls = [];
  const { env, db, advanceTime } = makeTestEnv({ clockNow: 1700000010000, fcmCalls });
  try {
    const trigRes = await worker.fetch(
      authedRequest("/phase0/trigger", {
        method: "POST",
        body: { variant: "B", count: 3, fcmToken: "pos-fcm-token-b", amountMinor: "250000" }
      }),
      env
    );
    assert.equal(trigRes.status, 201);
    assert.equal(fcmCalls.length, 3);
    assert.deepEqual(fcmCalls[0].body.message.data, {
      variant: "B",
      hintSequence: "1"
    });

    advanceTime(500);
    const syncAll = await worker.fetch(authedRequest("/phase0/sync?cursor=0&limit=2"), env);
    assert.equal(syncAll.status, 200);
    const page1 = await syncAll.json();
    assert.equal(page1.events.length, 2);
    assert.deepEqual(
      page1.events.map((e) => e.serverSequence),
      [1, 2]
    );
    assert.equal(page1.nextCursor, 2);
    assert.equal(page1.latestSequence, 3);
    assert.equal(page1.hasMore, true);

    const syncPage2 = await worker.fetch(authedRequest("/phase0/sync?cursor=2&limit=2"), env);
    assert.equal(syncPage2.status, 200);
    const page2 = await syncPage2.json();
    assert.equal(page2.events.length, 1);
    assert.equal(page2.events[0].serverSequence, 3);
    assert.equal(page2.nextCursor, 3);
    assert.equal(page2.hasMore, false);

    const badCursor = await worker.fetch(authedRequest("/phase0/sync?cursor=-1"), env);
    assert.equal(badCursor.status, 400);
  } finally {
    db.close();
  }
});

test("Slice 3: POST /phase0/ack records per-device telemetry idempotently and rejects unknown events", async () => {
  const { env, db } = makeTestEnv({ clockNow: 1700000020000 });
  try {
    const trig = await worker.fetch(
      authedRequest("/phase0/trigger", {
        method: "POST",
        body: { variant: "A", count: 1 }
      }),
      env
    );
    const { events } = await trig.json();
    const eventId = events[0].eventId;

    const ackPayload = {
      deviceId: "pos-android7-01",
      eventId,
      fcmReceivedAt: 1700000020200,
      dbPersistedAt: 1700000020230,
      popupShownAt: 1700000020280,
      ackSentAt: 1700000020300
    };

    const ack1 = await worker.fetch(authedRequest("/phase0/ack", { method: "POST", body: ackPayload }), env);
    assert.equal(ack1.status, 200);
    const body1 = await ack1.json();
    assert.equal(body1.recorded, 1);

    // Retry same (deviceId, eventId) must remain idempotent
    const ackRetry = await worker.fetch(authedRequest("/phase0/ack", { method: "POST", body: ackPayload }), env);
    assert.equal(ackRetry.status, 200);

    // Different device ACKing same event is recorded separately
    const ackDevice2 = await worker.fetch(
      authedRequest("/phase0/ack", {
        method: "POST",
        body: { ...ackPayload, deviceId: "receiver-02", ackSentAt: 1700000020450 }
      }),
      env
    );
    assert.equal(ackDevice2.status, 200);

    const unknownAck = await worker.fetch(
      authedRequest("/phase0/ack", {
        method: "POST",
        body: { ...ackPayload, eventId: "00000000-0000-4000-8000-000000000000" }
      }),
      env
    );
    assert.equal(unknownAck.status, 404);
  } finally {
    db.close();
  }
});

test("Slice 4: GET /phase0/report computes delivery rate and p50/p95/p99 latency breakdown for Variant A and B", async () => {
  const { env, db } = makeTestEnv({ clockNow: 1700000100000 });
  try {
    // Trigger 5 Variant A events and 2 Variant B events (only 1 B acked -> 50% B delivery)
    const resA = await worker.fetch(
      authedRequest("/phase0/trigger", { method: "POST", body: { variant: "A", count: 5 } }),
      env
    );
    const eventsA = (await resA.json()).events;

    const resB = await worker.fetch(
      authedRequest("/phase0/trigger", { method: "POST", body: { variant: "B", count: 2 } }),
      env
    );
    const eventsB = (await resB.json()).events;

    // Known-good latencies for A: end-to-end ackSentAt - serverAcceptedAt = [100, 200, 300, 400, 1000] ms
    const ackLatenciesA = [100, 200, 300, 400, 1000];
    for (let i = 0; i < eventsA.length; i++) {
      const base = eventsA[i].serverAcceptedAt;
      const lat = ackLatenciesA[i];
      await worker.fetch(
        authedRequest("/phase0/ack", {
          method: "POST",
          body: {
            deviceId: "pos-01",
            eventId: eventsA[i].eventId,
            fcmReceivedAt: base + Math.floor(lat / 2),
            dbPersistedAt: base + Math.floor(lat / 2) + 10,
            popupShownAt: base + lat - 20,
            ackSentAt: base + lat
          }
        }),
        env
      );
    }

    // Known-good latency for B[0]: 500ms; B[1] left unacked
    await worker.fetch(
      authedRequest("/phase0/ack", {
        method: "POST",
        body: {
          deviceId: "pos-01",
          eventId: eventsB[0].eventId,
          fcmReceivedAt: eventsB[0].serverAcceptedAt + 150,
          dbPersistedAt: eventsB[0].serverAcceptedAt + 350,
          popupShownAt: eventsB[0].serverAcceptedAt + 420,
          ackSentAt: eventsB[0].serverAcceptedAt + 500
        }
      }),
      env
    );

    const reportRes = await worker.fetch(authedRequest("/phase0/report"), env);
    assert.equal(reportRes.status, 200);
    const report = await reportRes.json();

    assert.equal(report.variants.A.triggeredCount, 5);
    assert.equal(report.variants.A.ackedEventCount, 5);
    assert.equal(report.variants.A.deliveryRate, 1);
    assert.equal(report.variants.A.latencyMs.endToEndAck.p50, 300);
    assert.equal(report.variants.A.latencyMs.endToEndAck.p95, 1000);
    assert.equal(report.variants.A.latencyMs.endToEndAck.p99, 1000);
    assert.equal(report.variants.A.latencyMs.popupShown.p50, 280);

    assert.equal(report.variants.B.triggeredCount, 2);
    assert.equal(report.variants.B.ackedEventCount, 1);
    assert.equal(report.variants.B.deliveryRate, 0.5);
    assert.equal(report.variants.B.latencyMs.endToEndAck.p50, 500);
  } finally {
    db.close();
  }
});
