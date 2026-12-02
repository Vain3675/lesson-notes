import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.js";

const DEVICE = "device-0123456789abcdef";

function fakeKV() {
  const m = new Map();
  return { m, get: async (k) => (m.has(k) ? m.get(k) : null), put: async (k, v) => void m.set(k, v) };
}

function env(extra = {}) {
  return { USAGE: fakeKV(), ASSEMBLYAI_API_KEY: "stt-key", ANTHROPIC_API_KEY: "claude-key", FREE_MINUTES_PER_MONTH: "10", ...extra };
}

/** Replaces global fetch with a scripted upstream and records the calls. */
function upstream(handlers) {
  const calls = [];
  globalThis.fetch = async (url, init = {}) => {
    let body = init.body;
    if (body && typeof body !== "string") body = Buffer.from(await new Response(body).arrayBuffer());
    calls.push({ url: String(url), init, body });
    for (const [match, respond] of handlers) {
      if (String(url).includes(match)) {
        const r = respond({ url: String(url), init, body });
        return new Response(JSON.stringify(r.body), { status: r.status || 200 });
      }
    }
    throw new Error("unexpected upstream call " + url);
  };
  return calls;
}

const req = (path, init = {}) =>
  new Request("https://api.test" + path, { ...init, headers: { "x-device-id": DEVICE, ...(init.headers || {}) } });

const upload = (seconds = 60, bytes = 2000) =>
  req("/v1/recordings", {
    method: "POST",
    body: new Uint8Array(bytes),
    headers: { "content-length": String(bytes), "x-duration-seconds": String(seconds) },
  });

test("upload forwards the audio and returns a job", async () => {
  const e = env();
  const calls = upstream([
    ["/v2/upload", () => ({ body: { upload_url: "https://cdn/x" } })],
    ["/v2/transcript", () => ({ body: { id: "job-12345678" } })],
  ]);
  const res = await worker.fetch(upload(), e);
  assert.equal(res.status, 200);
  assert.deepEqual(await res.json(), { job: "job-12345678" });
  assert.equal(calls[0].init.headers.authorization, "stt-key");
  assert.equal(calls[0].body.length, 2000);
  assert.deepEqual(JSON.parse(calls[1].body), { audio_url: "https://cdn/x", language_detection: true });
});

test("polling charges usage once, from the measured duration", async () => {
  const e = env();
  let status = "processing";
  upstream([
    ["/v2/upload", () => ({ body: { upload_url: "u" } })],
    ["/v2/transcript/job-12345678", () => ({ body: { status, text: "hello class", audio_duration: 125 } })],
    ["/v2/transcript", () => ({ body: { id: "job-12345678" } })],
  ]);
  await worker.fetch(upload(), e);
  assert.deepEqual(await (await worker.fetch(req("/v1/recordings/job-12345678"), e)).json(), { status: "processing" });
  status = "completed";
  const done = await (await worker.fetch(req("/v1/recordings/job-12345678"), e)).json();
  assert.deepEqual(done, { status: "completed", transcript: "hello class" });
  await worker.fetch(req("/v1/recordings/job-12345678"), e);
  assert.deepEqual(await (await worker.fetch(req("/v1/usage"), e)).json(), { usedMinutes: 3, limitMinutes: 10 });
});

test("another device cannot read a job", async () => {
  const e = env();
  upstream([
    ["/v2/upload", () => ({ body: { upload_url: "u" } })],
    ["/v2/transcript", () => ({ body: { id: "job-12345678" } })],
  ]);
  await worker.fetch(upload(), e);
  const res = await worker.fetch(req("/v1/recordings/job-12345678", { headers: { "x-device-id": "someone-else-0123456789" } }), e);
  assert.equal(res.status, 404);
});

test("monthly quota and daily cap block uploads before any upstream call", async () => {
  const calls = upstream([]);
  let res = await worker.fetch(upload(11 * 60), env());
  assert.equal(res.status, 402);
  assert.equal((await res.json()).error, "quota");
  res = await worker.fetch(upload(120), env({ DAILY_CAP_MINUTES: "1" }));
  assert.equal(res.status, 503);
  assert.equal(calls.length, 0);
});

test("oversized, empty and unidentified uploads are rejected", async () => {
  upstream([]);
  assert.equal((await worker.fetch(upload(60, 2 * 1024 * 1024), env({ MAX_UPLOAD_MB: "1" }))).status, 413);
  assert.equal((await worker.fetch(req("/v1/recordings", { method: "POST" }), env())).status, 400);
  assert.equal((await worker.fetch(new Request("https://api.test/v1/usage"), env())).status, 400);
});

test("notes calls Claude with the chosen style and returns the text", async () => {
  const e = env();
  const calls = upstream([
    ["api.anthropic.com", () => ({ body: { content: [{ type: "text", text: "TITLE: Cells\n## Notes" }], stop_reason: "end_turn" } })],
  ]);
  const res = await worker.fetch(req("/v1/notes", { method: "POST", body: JSON.stringify({ transcript: "mitochondria", style: 3 }) }), e);
  assert.deepEqual(await res.json(), { notes: "TITLE: Cells\n## Notes" });
  const sent = JSON.parse(calls[0].body);
  assert.equal(sent.model, "claude-haiku-5-5");
  assert.match(sent.system, /flashcards/);
  assert.match(sent.messages[0].content, /mitochondria/);
  assert.equal(calls[0].init.headers["x-api-key"], "claude-key");
});

test("notes are rate limited per day and upstream errors do not leak details", async () => {
  const e = env({ NOTES_PER_DAY: "1" });
  upstream([["api.anthropic.com", () => ({ status: 401, body: { error: { message: "invalid x-api-key sk-secret" } } })]]);
  const body = JSON.stringify({ transcript: "x" });
  const first = await worker.fetch(req("/v1/notes", { method: "POST", body }), e);
  assert.equal(first.status, 502);
  assert.doesNotMatch(JSON.stringify(await first.json()), /sk-secret/);
  assert.equal((await worker.fetch(req("/v1/notes", { method: "POST", body }), e)).status, 429);
  assert.equal((await worker.fetch(req("/v1/notes", { method: "POST", body: "{}" }), env())).status, 400);
});
