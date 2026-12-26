// The One Peace app's Worker.
//
//   GET  /health      -> { ok: true }                      (no key needed, says nothing else)
//   POST /transcribe  -> { text, ms, bytes, model, ... }   (needs the access key)
//
// /transcribe takes the audio file as the request body (WAV, FLAC, MP3, M4A, OGG) and
// returns the words. Nothing is stored and nothing is logged: the audio and the text
// only pass through.

import { Buffer } from "node:buffer";

export const MODEL = "@cf/openai/whisper-large-v3-turbo";
export const MAX_AUDIO_BYTES = 25 * 1024 * 1024;

const JSON_HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };

function reply(status, body) {
  return new Response(JSON.stringify(body), { status, headers: JSON_HEADERS });
}

export async function sha256Hex(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

// Compares two strings without stopping at the first difference.
function sameText(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

export async function hasAccess(request, env) {
  const allowed = String(env.ACCESS_KEY_SHA256 || "")
    .split(",")
    .map((s) => s.trim().toLowerCase())
    .filter((s) => /^[0-9a-f]{64}$/.test(s));
  if (allowed.length === 0) return false;
  const header = request.headers.get("authorization") || "";
  const match = /^Bearer\s+(\S+)$/i.exec(header);
  if (!match) return false;
  const given = await sha256Hex(match[1]);
  let ok = false;
  for (const hash of allowed) if (sameText(given, hash)) ok = true;
  return ok;
}

async function transcribe(request, env, url) {
  const declared = Number(request.headers.get("content-length") || 0);
  if (declared > MAX_AUDIO_BYTES) return reply(413, { error: "audio_too_big", max_bytes: MAX_AUDIO_BYTES });
  const audio = await request.arrayBuffer();
  if (audio.byteLength === 0) return reply(400, { error: "no_audio" });
  if (audio.byteLength > MAX_AUDIO_BYTES) return reply(413, { error: "audio_too_big", max_bytes: MAX_AUDIO_BYTES });

  const input = { audio: Buffer.from(audio).toString("base64"), task: "transcribe", language: "en" };
  // Optional switches, used by the voice test to find the best settings.
  if (url.searchParams.get("vad") === "1") input.vad_filter = true;
  const prompt = url.searchParams.get("prompt");
  if (prompt) input.initial_prompt = prompt.slice(0, 800);

  const started = Date.now();
  let result;
  try {
    result = await env.AI.run(MODEL, input);
  } catch (err) {
    // The error text comes from Workers AI (for example "daily free limit reached").
    // It never contains the audio or the words.
    return reply(502, { error: "transcription_failed", detail: String(err && err.message ? err.message : err).slice(0, 300) });
  }
  const ms = Date.now() - started;

  return reply(200, {
    text: typeof result.text === "string" ? result.text.trim() : "",
    ms,
    bytes: audio.byteLength,
    model: MODEL,
    word_count: result.word_count ?? null,
    audio_seconds: result.transcription_info?.duration ?? null,
    segments: url.searchParams.get("segments") === "1" ? (result.segments ?? []) : undefined,
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health") return reply(200, { ok: true });
    if (url.pathname === "/transcribe") {
      if (request.method !== "POST") return reply(405, { error: "use_post" });
      if (!(await hasAccess(request, env))) return reply(401, { error: "no_access" });
      return transcribe(request, env, url);
    }
    return reply(404, { error: "not_found" });
  },
};
