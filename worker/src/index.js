// The One Peace app's Worker.
//
//   GET  /health        -> { ok: true }                    (no key needed, says nothing else)
//   POST /transcribe    -> { text, ms, bytes, model, ... } (everything below needs the access key)
//   POST /extract       -> entries suggested from spoken words
//   GET  /check         -> is Notion reachable and set up?
//   GET  /days?from&to  -> the days in Log Pose between two dates
//   POST /day           -> save fields on one day (makes the day's page if missing)
//   POST /day/journal   -> add a spoken journal to the body of a day's page
//   GET  /habits        -> the habit list
//   POST /habits        -> one change to the habit list
//
// Requests for Notion carry "x-space: practice" to use the practice copies.
//
// /transcribe takes the audio file as the request body (WAV, FLAC, MP3, M4A, OGG) and
// returns the words. Nothing is stored and nothing is logged: the audio and the text
// only pass through.

import { Buffer } from "node:buffer";
import { NotionError, spaceFor, check, readDays, saveDay, addJournal, readHabits, changeHabit } from "./notion.js";
import { extract } from "./extract.js";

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
  // ACCESS_KEY_SHA256 is in wrangler.toml (test keys). APP_KEY_SHA256 is a secret set by
  // the deploy: the hash of the key built into the phone app.
  const allowed = `${env.ACCESS_KEY_SHA256 || ""},${env.APP_KEY_SHA256 || ""}`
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

async function readJson(request) {
  const declared = Number(request.headers.get("content-length") || 0);
  if (declared > 512 * 1024) return null;
  try {
    const body = await request.json();
    return body && typeof body === "object" ? body : null;
  } catch {
    return null;
  }
}

async function notionRoute(request, env, url) {
  const space = spaceFor(request, env);
  if (!space) return reply(503, { error: "space_not_set_up" });
  const get = request.method === "GET";
  const post = request.method === "POST";
  const body = post ? await readJson(request) : null;
  if (post && !body) return reply(400, { error: "bad_json" });
  try {
    if (url.pathname === "/check" && get) {
      return reply(200, { ...(await check(env, space)), voice: !!env.AI, practice: space.practice });
    }
    if (url.pathname === "/days" && get) {
      return reply(200, { days: await readDays(env, space, url.searchParams.get("from"), url.searchParams.get("to")) });
    }
    if (url.pathname === "/day" && post) return reply(200, await saveDay(env, space, body));
    if (url.pathname === "/day/journal" && post) return reply(200, await addJournal(env, space, body));
    if (url.pathname === "/habits" && get) return reply(200, await readHabits(env, space));
    if (url.pathname === "/habits" && post) return reply(200, await changeHabit(env, space, body));
    return reply(405, { error: "wrong_method" });
  } catch (err) {
    if (err instanceof NotionError) {
      const status = err.status >= 400 && err.status < 600 ? err.status : 502;
      return reply(status === 401 ? 502 : status, { error: err.code, detail: err.message });
    }
    return reply(500, { error: "worker_error" });
  }
}

const NOTION_PATHS = new Set(["/check", "/days", "/day", "/day/journal", "/habits"]);

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health") return reply(200, { ok: true });
    const known = url.pathname === "/transcribe" || url.pathname === "/extract" || NOTION_PATHS.has(url.pathname);
    if (!known) return reply(404, { error: "not_found" });
    if (!(await hasAccess(request, env))) return reply(401, { error: "no_access" });

    if (url.pathname === "/transcribe") {
      if (request.method !== "POST") return reply(405, { error: "use_post" });
      return transcribe(request, env, url);
    }
    if (url.pathname === "/extract") {
      if (request.method !== "POST") return reply(405, { error: "use_post" });
      const body = await readJson(request);
      if (!body) return reply(400, { error: "bad_json" });
      try {
        return reply(200, await extract(env, body));
      } catch (err) {
        // "JSON Mode couldn't be met" and the daily limit both land here. The app
        // falls back to plain taps.
        return reply(200, { ok: false, error: "model_failed", detail: String(err?.message || err).slice(0, 200) });
      }
    }
    return notionRoute(request, env, url);
  },
};
