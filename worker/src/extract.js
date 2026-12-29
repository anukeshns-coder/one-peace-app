// Turns what was said into entries: gratitudes, top 3, mood, energy and so on.
//
// A language model on Workers AI reads the words and suggests the entries. Its answer is
// never trusted as it comes: every part is checked here, and anything odd is dropped so
// the app can fall back to plain taps. The words are not stored or logged.

export const EXTRACT_MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";

const MAX_TEXT = 60_000;

const NIGHT_SCHEMA = {
  type: "object",
  properties: {
    gratitudes: { type: "array", items: { type: "string" } },
    done: { type: "array", items: { type: "string", enum: ["yes", "no", "unknown"] } },
    tomorrow: { type: "array", items: { type: "string" } },
    mood: { type: "string", enum: ["-3", "-2", "-1", "0", "1", "2", "3", "unknown"] },
    energy: { type: "string", enum: ["very low", "low", "normal", "high", "very high", "unknown"] },
    felt: { type: "array", items: { type: "string" } },
  },
  required: ["gratitudes", "done", "tomorrow", "mood", "energy", "felt"],
};

const LIST_SCHEMA = {
  type: "object",
  properties: { items: { type: "array", items: { type: "string" } } },
  required: ["items"],
};

function nightPrompt(body) {
  const top3 = (body.top3 || []).map((t, i) => `${i + 1}. ${t || "(none set)"}`).join("\n");
  const felt = (body.feltOptions || []).join(", ");
  const parts = (body.sections || [])
    .filter((s) => s && typeof s.text === "string" && s.text.trim())
    .map((s) => `[${LABELS[s.q] || "Spoken journal"}]\n${s.text.trim()}`)
    .join("\n\n");
  const system =
    "You turn a person's spoken evening journal into short entries. The words come from speech-to-text, so expect small mistakes. " +
    "Use only what the person said. Never invent. If something was not said, leave it empty or answer unknown. " +
    "Keep the person's own wording, tidied into one short line each, in Australian English. Answer in JSON only.";
  const user =
    `Fill these in from the journal below.\n\n` +
    `gratitudes: up to three things the person said they are grateful for or that were good today. One short line each.\n` +
    `done: for each of today's top three tasks, in order, "yes" if the person said it got done, "no" if they said it did not, "unknown" if they did not say. Always three answers.\n` +
    `Today's top three were:\n${top3 || "(none set)"}\n` +
    `tomorrow: up to three tasks the person named as tomorrow's priorities. One short line each, starting with a verb where it fits.\n` +
    `mood: where the person said their mood sat today, as a number from -3 (very low) through 0 (steady, even, fine, okay) to 3 (very high). "unknown" if not said.\n` +
    `energy: the person's energy today: very low, low, normal, high or very high. "unknown" if not said.\n` +
    `felt: any of these that the person said showed up today, copied exactly: ${felt || "(none)"}. Empty if none were said.\n\n` +
    `The journal:\n\n${parts}`;
  return { system, user };
}

const LABELS = {
  gratitude: "Answer to: what are three good things from today?",
  top3done: "Answer to: did today's top three get done?",
  tomorrow: "Answer to: what are tomorrow's top three?",
  mood: "Answer to: how was your mood?",
  energy: "Answer to: and your energy?",
  felt: "Answer to: did anything show up today?",
  talk: "Open talk about the day",
  all: "Spoken journal",
};

function tidyLine(s) {
  const line = String(s ?? "").replace(/\s+/g, " ").trim().slice(0, 300);
  if (!line || /^(unknown|none|n\/a|not said|nothing)\.?$/i.test(line)) return "";
  return line;
}

function tidyList(list, max) {
  return (Array.isArray(list) ? list : []).map(tidyLine).filter(Boolean).slice(0, max);
}

const ENERGY = { "very low": 1, low: 2, normal: 3, high: 4, "very high": 5 };

/** Checks the model's answer for the night journal. Anything unusable becomes empty. */
export function checkNight(raw, body) {
  const a = raw && typeof raw === "object" ? raw : {};
  const done = [0, 1, 2].map((i) => {
    const v = String((Array.isArray(a.done) ? a.done[i] : "") ?? "").toLowerCase();
    return v === "yes" ? true : v === "no" ? false : null;
  });
  const moodNumber = Number.parseInt(String(a.mood ?? ""), 10);
  const mood = Number.isInteger(moodNumber) && moodNumber >= -3 && moodNumber <= 3 && /^[+-]?\d$/.test(String(a.mood).trim()) ? moodNumber : null;
  const energy = ENERGY[String(a.energy ?? "").toLowerCase().trim()] ?? null;
  const options = body.feltOptions || [];
  const felt = [];
  for (const said of Array.isArray(a.felt) ? a.felt : []) {
    const want = String(said ?? "").toLowerCase().replace(/[^\p{L}\p{N} /]/gu, "").trim();
    if (!want) continue;
    const match = options.find((o) => o.toLowerCase().replace(/[^\p{L}\p{N} /]/gu, "").trim() === want);
    if (match && !felt.includes(match)) felt.push(match);
  }
  return {
    gratitudes: tidyList(a.gratitudes, 3),
    done,
    tomorrow: tidyList(a.tomorrow, 3),
    mood,
    energy,
    felt,
  };
}

async function ask(env, system, user, schema) {
  const result = await env.AI.run(EXTRACT_MODEL, {
    messages: [{ role: "system", content: system }, { role: "user", content: user }],
    response_format: { type: "json_schema", json_schema: schema },
    temperature: 0,
    max_tokens: 700,
  });
  let answer = result?.response;
  if (typeof answer === "string") {
    try { answer = JSON.parse(answer); } catch { answer = null; }
  }
  return answer;
}

export async function extract(env, body) {
  const kind = body?.kind;
  if (kind === "night") {
    const { system, user } = nightPrompt(body);
    if (user.length > MAX_TEXT) return { ok: false, error: "too_long" };
    const answer = await ask(env, system, user, NIGHT_SCHEMA);
    if (!answer) return { ok: false, error: "no_answer" };
    return { ok: true, ...checkNight(answer, body) };
  }
  if (kind === "list") {
    const text = String(body.text || "").trim();
    if (!text) return { ok: true, items: [] };
    if (text.length > MAX_TEXT) return { ok: false, error: "too_long" };
    const max = Math.min(Math.max(Number(body.max) || 3, 1), 5);
    const answer = await ask(
      env,
      "You split a person's spoken words into a short list. The words come from speech-to-text. Use only what was said. Never invent. Answer in JSON only.",
      `The person was asked: "${String(body.question || "What are your top three for today?").slice(0, 200)}"\n` +
        `List what they named, up to ${max} items, one short line each in their own wording, in Australian English.\n\nThey said:\n${text}`,
      LIST_SCHEMA,
    );
    if (!answer) return { ok: false, error: "no_answer" };
    return { ok: true, items: tidyList(answer.items, max) };
  }
  return { ok: false, error: "bad_kind" };
}
