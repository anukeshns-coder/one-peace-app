import test from "node:test";
import assert from "node:assert/strict";
import worker, { sha256Hex, MODEL, MAX_AUDIO_BYTES } from "../src/index.js";

const KEY = "test-key-not-a-real-one";

async function makeEnv(run) {
  return { ACCESS_KEY_SHA256: await sha256Hex(KEY), AI: { run } };
}

function post(body, headers = {}, query = "") {
  return new Request("https://w.example/transcribe" + query, { method: "POST", body, headers });
}

test("health needs no key and says nothing else", async () => {
  const res = await worker.fetch(new Request("https://w.example/health"), {});
  assert.equal(res.status, 200);
  assert.deepEqual(await res.json(), { ok: true });
});

test("no key, a wrong key, or no hash set are all refused, and the model is not called", async () => {
  let calls = 0;
  const env = await makeEnv(async () => { calls++; return { text: "x" }; });
  assert.equal((await worker.fetch(post("abc"), env)).status, 401);
  assert.equal((await worker.fetch(post("abc", { authorization: "Bearer wrong" }), env)).status, 401);
  const unset = { AI: env.AI };
  assert.equal((await worker.fetch(post("abc", { authorization: `Bearer ${KEY}` }), unset)).status, 401);
  assert.equal(calls, 0);
});

test("the right key sends the audio to the model as base64 and returns the words", async () => {
  let seen;
  const env = await makeEnv(async (model, input) => {
    seen = { model, input };
    return { text: " hello there ", word_count: 2, transcription_info: { duration: 1.5 } };
  });
  const res = await worker.fetch(post(new Uint8Array([1, 2, 3, 250]), { authorization: `Bearer ${KEY}` }, "?vad=1&prompt=Kesh"), env);
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.text, "hello there");
  assert.equal(body.bytes, 4);
  assert.equal(body.audio_seconds, 1.5);
  assert.equal(body.segments, undefined);
  assert.equal(seen.model, MODEL);
  assert.equal(seen.input.audio, Buffer.from([1, 2, 3, 250]).toString("base64"));
  assert.equal(seen.input.language, "en");
  assert.equal(seen.input.vad_filter, true);
  assert.equal(seen.input.initial_prompt, "Kesh");
});

test("empty and oversized audio are refused", async () => {
  const env = await makeEnv(async () => ({ text: "x" }));
  const auth = { authorization: `Bearer ${KEY}` };
  assert.equal((await worker.fetch(post(new Uint8Array(0), auth), env)).status, 400);
  const big = await worker.fetch(post("abc", { ...auth, "content-length": String(MAX_AUDIO_BYTES + 1) }), env);
  assert.equal(big.status, 413);
});

test("a model failure gives a clear error and no words", async () => {
  const env = await makeEnv(async () => { throw new Error("daily limit"); });
  const res = await worker.fetch(post("abc", { authorization: `Bearer ${KEY}` }), env);
  assert.equal(res.status, 502);
  assert.equal((await res.json()).error, "transcription_failed");
});

test("other paths and methods", async () => {
  const env = await makeEnv(async () => ({ text: "x" }));
  assert.equal((await worker.fetch(new Request("https://w.example/"), env)).status, 404);
  assert.equal((await worker.fetch(new Request("https://w.example/transcribe"), env)).status, 401);
  assert.equal((await worker.fetch(new Request("https://w.example/transcribe", { headers: { authorization: `Bearer ${KEY}` } }), env)).status, 405);
  assert.equal((await worker.fetch(new Request("https://w.example/days?from=2026-12-01&to=2026-12-02"), env)).status, 401);
});
