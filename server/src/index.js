// Lesson Notes API: holds the provider keys, transcribes recordings and writes notes.
//
//   POST /v1/recordings        audio body            -> { job }
//   GET  /v1/recordings/:job                         -> { status, transcript? }
//   POST /v1/notes             { transcript, style } -> { notes }
//   GET  /v1/usage                                   -> { usedMinutes, limitMinutes }
//
// Every request carries x-device-id, a random ID the app generates on first launch.

import { STYLE_COUNT, systemPrompt } from "./prompt.js";

const STT = "https://api.assemblyai.com";
const CLAUDE = "https://api.anthropic.com/v1/messages";
const MAX_TRANSCRIPT_CHARS = 600_000;

class ApiError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

const json = (body, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json; charset=utf-8" } });

const num = (v, fallback) => (Number.isFinite(Number(v)) && v !== undefined && v !== "" ? Number(v) : fallback);
const month = () => new Date().toISOString().slice(0, 7);
const day = () => new Date().toISOString().slice(0, 10);

async function counter(env, key) {
  return num(await env.USAGE.get(key), 0);
}

async function add(env, key, amount, ttlDays) {
  const next = (await counter(env, key)) + amount;
  await env.USAGE.put(key, String(next), { expirationTtl: ttlDays * 86400 });
  return next;
}

function deviceId(request) {
  const id = request.headers.get("x-device-id") || "";
  if (!/^[A-Za-z0-9-]{16,64}$/.test(id)) throw new ApiError(400, "bad_device", "Missing or invalid device ID.");
  return id;
}

function limits(env) {
  return {
    monthlySec: num(env.FREE_MINUTES_PER_MONTH, 120) * 60,
    dailyCapSec: num(env.DAILY_CAP_MINUTES, 600) * 60,
    notesPerDay: num(env.NOTES_PER_DAY, 40),
    maxUploadBytes: num(env.MAX_UPLOAD_MB, 80) * 1024 * 1024,
  };
}

async function checkAudioQuota(env, device, wantedSec) {
  const lim = limits(env);
  const used = await counter(env, `u:${device}:${month()}`);
  if (used + wantedSec > lim.monthlySec) {
    const left = Math.max(0, Math.floor((lim.monthlySec - used) / 60));
    throw new ApiError(402, "quota", `You have ${left} of your ${lim.monthlySec / 60} recording minutes left this month, which is not enough for this recording.`);
  }
  if ((await counter(env, `g:${day()}`)) + wantedSec > lim.dailyCapSec) {
    throw new ApiError(503, "busy", "The service has reached its limit for today. Your recording is saved on your phone; try again tomorrow.");
  }
}

async function stt(env, path, init = {}) {
  if (!env.ASSEMBLYAI_API_KEY) throw new ApiError(500, "not_configured", "The server has no transcription key configured.");
  const res = await fetch(STT + path, { ...init, headers: { authorization: env.ASSEMBLYAI_API_KEY, ...(init.headers || {}) } });
  const body = await res.json().catch(() => ({}));
  if (!res.ok) {
    console.error("transcription service error", res.status, JSON.stringify(body));
    throw new ApiError(502, "transcription_failed", "The transcription service returned an error. Try again in a moment.");
  }
  return body;
}

async function createRecording(request, env) {
  const device = deviceId(request);
  const lim = limits(env);
  const size = num(request.headers.get("content-length"), 0);
  const claimedSec = Math.max(1, Math.floor(num(request.headers.get("x-duration-seconds"), 0)));
  if (!request.body || size <= 0) throw new ApiError(400, "empty", "The recording is empty.");
  if (size > lim.maxUploadBytes) throw new ApiError(413, "too_large", "This recording is too long to upload. Split the lesson into shorter recordings.");
  await checkAudioQuota(env, device, claimedSec);

  const upload = await stt(env, "/v2/upload", {
    method: "POST",
    headers: { "content-type": "application/octet-stream", "content-length": String(size) },
    body: request.body,
    duplex: "half",
  });
  const options = { audio_url: upload.upload_url, language_detection: true };
  if (env.STT_MODELS) options.speech_models = env.STT_MODELS.split(",").map((s) => s.trim());
  const lang = request.headers.get("x-language") || "";
  if (/^[a-z]{2}(_[a-z]{2})?$/.test(lang)) {
    options.language_code = lang;
    delete options.language_detection;
  }
  const job = await stt(env, "/v2/transcript", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(options),
  });
  await env.USAGE.put(`j:${job.id}`, JSON.stringify({ device, charged: false }), { expirationTtl: 7 * 86400 });
  return json({ job: job.id });
}

async function getRecording(request, env, jobId) {
  const device = deviceId(request);
  const record = JSON.parse((await env.USAGE.get(`j:${jobId}`)) || "null");
  if (!record || record.device !== device) throw new ApiError(404, "not_found", "That recording was not found. Upload it again.");

  const job = await stt(env, `/v2/transcript/${encodeURIComponent(jobId)}`);
  if (job.status === "error") {
    console.error("transcription job failed", jobId, job.error);
    return json({ status: "error", message: "The recording could not be transcribed. It may be silent or damaged." });
  }
  if (job.status !== "completed") return json({ status: "processing" });

  if (!record.charged) {
    const seconds = Math.ceil(num(job.audio_duration, 0));
    await env.USAGE.put(`j:${jobId}`, JSON.stringify({ device, charged: true }), { expirationTtl: 7 * 86400 });
    await add(env, `u:${device}:${month()}`, seconds, 62);
    await add(env, `g:${day()}`, seconds, 3);
  }
  return json({ status: "completed", transcript: job.text || "" });
}

async function createNotes(request, env) {
  const device = deviceId(request);
  if (!env.ANTHROPIC_API_KEY) throw new ApiError(500, "not_configured", "The server has no Claude key configured.");
  const body = await request.json().catch(() => null);
  const transcript = typeof body?.transcript === "string" ? body.transcript.trim() : "";
  const style = Number.isInteger(body?.style) && body.style >= 0 && body.style < STYLE_COUNT ? body.style : 0;
  if (!transcript) throw new ApiError(400, "empty", "The transcript is empty, so there is nothing to make notes from.");
  if (transcript.length > MAX_TRANSCRIPT_CHARS) throw new ApiError(413, "too_large", "This transcript is too long to turn into notes in one go.");

  const key = `n:${device}:${day()}`;
  if ((await counter(env, key)) >= limits(env).notesPerDay) {
    throw new ApiError(429, "rate_limited", "You have reached today's limit for making notes. Try again tomorrow.");
  }
  await add(env, key, 1, 2);

  const res = await fetch(CLAUDE, {
    method: "POST",
    headers: { "content-type": "application/json", "x-api-key": env.ANTHROPIC_API_KEY, "anthropic-version": "2023-06-01" },
    body: JSON.stringify({
      model: env.NOTES_MODEL || "claude-haiku-5-5",
      max_tokens: 8000,
      system: systemPrompt(style),
      messages: [{ role: "user", content: `Here is the lesson transcript:\n\n<transcript>\n${transcript}\n</transcript>` }],
    }),
  });
  const reply = await res.json().catch(() => ({}));
  if (!res.ok) {
    console.error("claude error", res.status, JSON.stringify(reply));
    const busy = res.status === 429 || res.status >= 500;
    throw new ApiError(busy ? 503 : 502, "notes_failed", busy ? "The notes service is busy right now. Try again in a moment." : "The notes could not be written. Try again.");
  }
  let notes = (reply.content || []).filter((b) => b.type === "text").map((b) => b.text).join("");
  if (!notes.trim()) throw new ApiError(502, "notes_failed", "The notes came back empty. Try again.");
  if (reply.stop_reason === "max_tokens") {
    notes += "\n\n*These notes were cut off because they reached the length limit. Try the short summary style.*";
  }
  return json({ notes });
}

async function getUsage(request, env) {
  const device = deviceId(request);
  const used = await counter(env, `u:${device}:${month()}`);
  return json({ usedMinutes: Math.ceil(used / 60), limitMinutes: limits(env).monthlySec / 60 });
}

export default {
  async fetch(request, env) {
    try {
      const { pathname } = new URL(request.url);
      const m = request.method;
      if (pathname === "/" || pathname === "/health") return json({ ok: true, service: "lesson-notes-api" });
      if (pathname === "/v1/recordings" && m === "POST") return await createRecording(request, env);
      const rec = pathname.match(/^\/v1\/recordings\/([A-Za-z0-9-]{8,64})$/);
      if (rec && m === "GET") return await getRecording(request, env, rec[1]);
      if (pathname === "/v1/notes" && m === "POST") return await createNotes(request, env);
      if (pathname === "/v1/usage" && m === "GET") return await getUsage(request, env);
      throw new ApiError(404, "not_found", "Not found.");
    } catch (e) {
      if (e instanceof ApiError) return json({ error: e.code, message: e.message }, e.status);
      console.error("unhandled", e && e.stack ? e.stack : e);
      return json({ error: "server_error", message: "Something went wrong on the server. Try again." }, 500);
    }
  },
};
