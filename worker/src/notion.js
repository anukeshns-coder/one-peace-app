// Everything the Worker does with Notion.
//
// The phone never talks to Notion itself. It sends small, plain requests here, and this
// file turns them into Notion API calls using the key kept in the Worker's secrets.
//
// Safety rules kept here:
//   - A field (column) is never removed. There is no code path that sends null for one.
//   - Only the databases named in wrangler.toml can be touched.
//   - Nothing is logged.

const NOTION = "https://api.notion.com/v1";
const VERSION = "2025-09-03";
const TEXT_LIMIT = 1900; // Notion allows 2000 characters in one piece of text

export class NotionError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

/** Which set of databases a request is for: the real ones or the practice copies. */
export function spaceFor(request, env) {
  const practice = (request.headers.get("x-space") || "").toLowerCase() === "practice";
  const pick = (name) => String(env[(practice ? "PRACTICE_" : "") + name] || "").trim();
  const space = {
    practice,
    logPose: pick("LOG_POSE_DS"),
    habits: pick("HABITS_DS"),
    captain: pick("CAPTAIN_PAGE"),
  };
  if (!space.logPose || !space.habits) return null;
  return space;
}

async function call(env, method, path, body, fetcher = fetch) {
  if (!env.NOTION_TOKEN) throw new NotionError(503, "no_notion_key", "The Notion key is not saved in the Worker.");
  let res;
  for (let attempt = 0; attempt < 3; attempt++) {
    res = await fetcher(NOTION + path, {
      method,
      headers: {
        authorization: `Bearer ${env.NOTION_TOKEN}`,
        "notion-version": VERSION,
        "content-type": "application/json",
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    // Notion asks callers to slow down with 429. Wait a moment and try again.
    if (res.status !== 429 && res.status < 500) break;
    await new Promise((r) => setTimeout(r, 400 * (attempt + 1)));
  }
  let data = null;
  try { data = await res.json(); } catch { /* an empty or odd body */ }
  if (!res.ok) {
    throw new NotionError(res.status, data?.code || "notion_error", String(data?.message || "Notion refused the request").slice(0, 300));
  }
  return data;
}

// ---------- Turning values into Notion's shapes and back ----------

export function richText(text) {
  const s = String(text ?? "");
  const out = [];
  for (let i = 0; i < s.length && out.length < 20; i += TEXT_LIMIT) {
    out.push({ type: "text", text: { content: s.slice(i, i + TEXT_LIMIT) } });
  }
  return out;
}

/** { t, v } from the phone -> a Notion property value. Unknown types are refused. */
export function toNotionValue(item) {
  const v = item?.v;
  switch (item?.t) {
    case "checkbox": return { checkbox: v === true };
    case "text": return { rich_text: richText(v) };
    case "title": return { title: richText(v) };
    case "select": return { select: v ? { name: String(v) } : null };
    case "multi": return { multi_select: (Array.isArray(v) ? v : []).map((name) => ({ name: String(name) })) };
    case "number": return { number: typeof v === "number" && Number.isFinite(v) ? v : null };
    case "date": return { date: v ? { start: String(v) } : null };
    case "relation": return { relation: (Array.isArray(v) ? v : []).map((id) => ({ id: String(id) })) };
    default: throw new NotionError(400, "bad_value", "Unknown kind of value");
  }
}

function plain(rich) {
  return (rich || []).map((r) => r.plain_text ?? r.text?.content ?? "").join("");
}

/** A Notion property value -> { id, t, v }. Kinds the app does not use come back as null. */
export function fromNotionValue(p) {
  if (!p) return null;
  const id = p.id;
  switch (p.type) {
    case "checkbox": return { id, t: "checkbox", v: p.checkbox === true };
    case "rich_text": return { id, t: "text", v: plain(p.rich_text) };
    case "title": return { id, t: "title", v: plain(p.title) };
    case "select": return { id, t: "select", v: p.select?.name ?? null };
    case "multi_select": return { id, t: "multi", v: (p.multi_select || []).map((o) => o.name) };
    case "number": return { id, t: "number", v: p.number ?? null };
    case "date": return { id, t: "date", v: p.date?.start ?? null };
    default: return null;
  }
}

function simplePage(page) {
  const props = {};
  for (const [name, value] of Object.entries(page.properties || {})) {
    const simple = fromNotionValue(value);
    if (simple) props[name] = simple;
  }
  return { id: page.id, props };
}

function toProperties(props) {
  const out = {};
  for (const [key, item] of Object.entries(props || {})) out[key] = toNotionValue(item);
  return out;
}

const isDate = (s) => typeof s === "string" && /^\d{4}-\d{2}-\d{2}$/.test(s);

async function queryAll(env, dataSource, body, fetcher, max = 200) {
  const pages = [];
  let cursor;
  do {
    const data = await call(env, "POST", `/data_sources/${dataSource}/query`, { ...body, page_size: 100, start_cursor: cursor }, fetcher);
    pages.push(...(data.results || []));
    cursor = data.has_more ? data.next_cursor : undefined;
  } while (cursor && pages.length < max);
  return pages;
}

// ---------- Days (Log Pose) ----------

async function findDay(env, space, date, fetcher) {
  const data = await call(env, "POST", `/data_sources/${space.logPose}/query`, {
    filter: { property: "Date", date: { equals: date } },
    page_size: 5,
  }, fetcher);
  return (data.results || [])[0] || null;
}

/** The days between two dates, as the app needs them. */
export async function readDays(env, space, from, to, fetcher = fetch) {
  if (!isDate(from) || !isDate(to)) throw new NotionError(400, "bad_date", "Dates look like 2026-12-30");
  const pages = await queryAll(env, space.logPose, {
    filter: { and: [
      { property: "Date", date: { on_or_after: from } },
      { property: "Date", date: { on_or_before: to } },
    ] },
    sorts: [{ property: "Date", direction: "ascending" }],
  }, fetcher);
  const days = [];
  const seen = new Set();
  for (const page of pages) {
    const simple = simplePage(page);
    const date = simple.props.Date?.v?.slice(0, 10);
    if (!date || seen.has(date)) continue; // a blank duplicate of a day is ignored
    seen.add(date);
    days.push({ date, ...simple });
  }
  return days;
}

/** Saves fields on one day. Makes the day's page first if it does not exist yet. */
export async function saveDay(env, space, body, fetcher = fetch) {
  const { date, title, props } = body || {};
  if (!isDate(date)) throw new NotionError(400, "bad_date", "Dates look like 2026-12-30");
  const properties = toProperties(props);
  let pageId = typeof body.pageId === "string" ? body.pageId : null;
  let created = false;

  if (pageId) {
    try {
      await call(env, "PATCH", `/pages/${pageId}`, { properties }, fetcher);
      return { pageId, created };
    } catch (err) {
      // The page the phone remembered is gone (deleted or archived). Look it up afresh.
      if (!(err instanceof NotionError) || (err.status !== 404 && err.code !== "object_not_found" && err.code !== "validation_error")) throw err;
      pageId = null;
    }
  }

  const existing = await findDay(env, space, date, fetcher);
  if (existing) {
    await call(env, "PATCH", `/pages/${existing.id}`, { properties }, fetcher);
    return { pageId: existing.id, created };
  }

  const first = {
    Day: { title: richText(title || date) },
    Date: { date: { start: date } },
  };
  if (space.captain) first.Captain = { relation: [{ id: space.captain }] };
  const before = await findDay(env, space, previousDate(date), fetcher);
  if (before) first["Previous day"] = { relation: [{ id: before.id }] };
  const parent = { type: "data_source_id", data_source_id: space.logPose };
  let page;
  try {
    page = await call(env, "POST", "/pages", { parent, properties: { ...first, ...properties } }, fetcher);
  } catch (err) {
    // A copy of Log Pose may have no "Captain" or "Previous day" field. The day is still
    // made, just without those two links.
    if (!(err instanceof NotionError) || err.code !== "validation_error" || !/Captain|Previous day/.test(err.message)) throw err;
    delete first.Captain;
    delete first["Previous day"];
    page = await call(env, "POST", "/pages", { parent, properties: { ...first, ...properties } }, fetcher);
  }
  return { pageId: page.id, created: true };
}

export function previousDate(date) {
  const d = new Date(date + "T00:00:00Z");
  d.setUTCDate(d.getUTCDate() - 1);
  return d.toISOString().slice(0, 10);
}

/** Cuts long text into paragraphs Notion will accept, at sentence ends where it can. */
export function paragraphs(text) {
  const out = [];
  for (const block of String(text || "").split(/\n{2,}/)) {
    let rest = block.trim();
    while (rest.length > TEXT_LIMIT) {
      let cut = rest.lastIndexOf(". ", TEXT_LIMIT);
      if (cut < TEXT_LIMIT / 2) cut = rest.lastIndexOf(" ", TEXT_LIMIT);
      if (cut < TEXT_LIMIT / 2) cut = TEXT_LIMIT - 1;
      out.push(rest.slice(0, cut + 1).trim());
      rest = rest.slice(cut + 1).trim();
    }
    if (rest) out.push(rest);
  }
  return out;
}

/** Adds a spoken journal to the body of a day's page, under its own heading.
 *  Sending the same one twice adds it once: the heading is looked for first. */
export async function addJournal(env, space, body, fetcher = fetch) {
  const { pageId, heading, text } = body || {};
  if (typeof pageId !== "string" || !heading || !text) throw new NotionError(400, "bad_journal", "Needs pageId, heading and text");
  const title = String(heading).slice(0, 200);
  let cursor;
  let looked = 0;
  do {
    const q = `?page_size=100${cursor ? `&start_cursor=${encodeURIComponent(cursor)}` : ""}`;
    const data = await call(env, "GET", `/blocks/${pageId}/children${q}`, undefined, fetcher);
    for (const block of data.results || []) {
      if (block.type === "heading_3" && plain(block.heading_3?.rich_text) === title) return { added: false };
    }
    looked += (data.results || []).length;
    cursor = data.has_more ? data.next_cursor : undefined;
  } while (cursor && looked < 1000);

  const children = [{ object: "block", type: "heading_3", heading_3: { rich_text: richText(title) } }];
  for (const p of paragraphs(text).slice(0, 90)) {
    children.push({ object: "block", type: "paragraph", paragraph: { rich_text: richText(p) } });
  }
  await call(env, "PATCH", `/blocks/${pageId}/children`, { children }, fetcher);
  return { added: true };
}

// ---------- Habits ----------

const FIELD_ID = "Log Pose field id";

/** "💧 3 handfuls of water" -> "3 handfuls of water" */
export function plainName(name) {
  return String(name || "").replace(/^[^\p{L}\p{N}]+/u, "").trim();
}

function leadingMark(name) {
  const m = /^[^\p{L}\p{N}]+/u.exec(String(name || ""));
  return m ? m[0] : "";
}

function schemaList(dataSource) {
  return Object.entries(dataSource.properties || {}).map(([name, p]) => ({
    id: p.id,
    name,
    type: p.type,
    options: (p.select?.options || p.multi_select?.options || undefined)?.map((o) => o.name),
  }));
}

/** The habit list, each with the Log Pose tick box it belongs to. */
export async function readHabits(env, space, fetcher = fetch) {
  const [logPose, rows] = await Promise.all([
    call(env, "GET", `/data_sources/${space.logPose}`, undefined, fetcher),
    queryAll(env, space.habits, { sorts: [{ property: "Order", direction: "ascending" }] }, fetcher),
  ]);
  const schema = schemaList(logPose);
  const boxes = schema.filter((p) => p.type === "checkbox");
  const habits = rows.map((row) => {
    const p = simplePage(row).props;
    const name = p.Habit?.v || "";
    const storedId = p[FIELD_ID]?.v || "";
    const box = boxes.find((b) => b.id === storedId)
      || boxes.find((b) => plainName(b.name).toLowerCase() === name.toLowerCase());
    return {
      rowId: row.id,
      name,
      group: p.Group?.v || "",
      order: p.Order?.v ?? 0,
      bounty: p["Bounty value"]?.v ?? 1,
      days: p["Which days"]?.v || [],
      activeFrom: p["Active from"]?.v || null,
      retiredOn: p["Retired on"]?.v || null,
      propId: box?.id || null,
      propName: box?.name || null,
    };
  });
  return {
    habits,
    fields: schema.filter((p) => ["select", "multi_select"].includes(p.type)).map(({ name, options }) => ({ name, options })),
  };
}

function habitRowProps(h) {
  const props = {};
  if (h.name !== undefined) props.Habit = { title: richText(h.name) };
  if (h.group !== undefined) props.Group = { select: h.group ? { name: String(h.group) } : null };
  if (h.order !== undefined) props.Order = { number: Number(h.order) };
  if (h.bounty !== undefined) props["Bounty value"] = { number: Number(h.bounty) };
  if (h.days !== undefined) props["Which days"] = { multi_select: (h.days || []).map((name) => ({ name })) };
  if (h.activeFrom !== undefined) props["Active from"] = { date: h.activeFrom ? { start: h.activeFrom } : null };
  if (h.retiredOn !== undefined) props["Retired on"] = { date: h.retiredOn ? { start: h.retiredOn } : null };
  return props;
}

async function ensureFieldId(env, space, fetcher) {
  const habits = await call(env, "GET", `/data_sources/${space.habits}`, undefined, fetcher);
  if (habits.properties?.[FIELD_ID]) return;
  await call(env, "PATCH", `/data_sources/${space.habits}`, { properties: { [FIELD_ID]: { type: "rich_text", rich_text: {} } } }, fetcher);
}

/** One change to the habit list. Nothing here can remove a tick box or its history. */
export async function changeHabit(env, space, body, fetcher = fetch) {
  const op = body?.op;

  if (op === "add") {
    const name = plainName(body.name).slice(0, 80);
    if (!name) throw new NotionError(400, "bad_habit", "A habit needs a name");
    let logPose = await call(env, "GET", `/data_sources/${space.logPose}`, undefined, fetcher);
    let box = schemaList(logPose).find((p) => plainName(p.name).toLowerCase() === name.toLowerCase());
    if (box && box.type !== "checkbox") throw new NotionError(409, "name_taken", "Log Pose already has a field with that name");
    if (!box) {
      logPose = await call(env, "PATCH", `/data_sources/${space.logPose}`, {
        properties: { [name]: { type: "checkbox", checkbox: {} } },
      }, fetcher);
      box = schemaList(logPose).find((p) => p.name === name);
      if (!box) throw new NotionError(502, "not_added", "Notion did not add the tick box");
    }
    const props = habitRowProps({ ...body, name });
    props[FIELD_ID] = { rich_text: richText(box.id) };
    let row;
    try {
      row = await call(env, "POST", "/pages", { parent: { type: "data_source_id", data_source_id: space.habits }, properties: props }, fetcher);
    } catch (err) {
      // The Habits list may not have the id field yet. Save without it.
      delete props[FIELD_ID];
      row = await call(env, "POST", "/pages", { parent: { type: "data_source_id", data_source_id: space.habits }, properties: props }, fetcher);
    }
    return { rowId: row.id, propId: box.id, propName: box.name, name };
  }

  if (op === "rename") {
    const name = plainName(body.name).slice(0, 80);
    if (!name || !body.rowId) throw new NotionError(400, "bad_habit", "Needs rowId and name");
    let propName = null;
    if (body.propId) {
      const logPose = await call(env, "GET", `/data_sources/${space.logPose}`, undefined, fetcher);
      const list = schemaList(logPose);
      const box = list.find((p) => p.id === body.propId);
      if (box) {
        propName = leadingMark(box.name) + name;
        const clash = list.find((p) => p.name === propName && p.id !== box.id);
        if (clash) throw new NotionError(409, "name_taken", "Log Pose already has a field with that name");
        // Renaming keeps the column and every old tick: Notion follows the hidden id.
        if (propName !== box.name) {
          await call(env, "PATCH", `/data_sources/${space.logPose}`, { properties: { [box.id]: { name: propName } } }, fetcher);
        }
      }
    }
    await call(env, "PATCH", `/pages/${body.rowId}`, { properties: habitRowProps({ name }) }, fetcher);
    return { rowId: body.rowId, name, propName };
  }

  if (op === "update") {
    if (!body.rowId) throw new NotionError(400, "bad_habit", "Needs rowId");
    const { group, order, bounty, days, activeFrom, retiredOn } = body;
    await call(env, "PATCH", `/pages/${body.rowId}`, { properties: habitRowProps({ group, order, bounty, days, activeFrom, retiredOn }) }, fetcher);
    return { rowId: body.rowId };
  }

  if (op === "seed") {
    // First fill of an empty Habits list from the tick boxes Log Pose already has.
    const existing = await call(env, "POST", `/data_sources/${space.habits}/query`, { page_size: 1 }, fetcher);
    if ((existing.results || []).length > 0) throw new NotionError(409, "not_empty", "The Habits list already has rows");
    await ensureFieldId(env, space, fetcher);
    const logPose = await call(env, "GET", `/data_sources/${space.logPose}`, undefined, fetcher);
    const boxes = schemaList(logPose).filter((p) => p.type === "checkbox");
    const missing = [];
    const plan = [];
    for (const h of body.habits || []) {
      const box = boxes.find((b) => b.name === h.propName);
      if (!box) missing.push(h.propName); else plan.push({ h, box });
    }
    if (missing.length) throw new NotionError(409, "missing_boxes", "Log Pose has no tick box named: " + missing.join(", ").slice(0, 200));
    let made = 0;
    for (const { h, box } of plan) {
      const props = habitRowProps(h);
      props[FIELD_ID] = { rich_text: richText(box.id) };
      await call(env, "POST", "/pages", { parent: { type: "data_source_id", data_source_id: space.habits }, properties: props }, fetcher);
      made++;
    }
    return { made };
  }

  throw new NotionError(400, "bad_op", "Unknown habit change");
}

/** A quick look that everything the app needs is reachable. Reads only. */
export async function check(env, space, fetcher = fetch) {
  const out = { notion: false, logPose: false, habits: false, habitCount: 0, problems: [] };
  try {
    await call(env, "GET", "/users/me", undefined, fetcher);
    out.notion = true;
  } catch (err) {
    out.problems.push("Notion did not accept the key: " + err.message);
    return out;
  }
  try {
    const lp = await call(env, "GET", `/data_sources/${space.logPose}`, undefined, fetcher);
    out.logPose = true;
    for (const need of ["Day", "Date", "Mood", "Energy", "Felt", "Today", "Grateful 1", "Tomorrow #1", "Done #1", "Woke up", "Bedtime"]) {
      if (!lp.properties?.[need]) out.problems.push(`Log Pose has no field called "${need}".`);
    }
  } catch (err) {
    out.problems.push("Log Pose could not be opened: " + err.message);
  }
  try {
    const rows = await queryAll(env, space.habits, {}, fetcher);
    out.habits = true;
    out.habitCount = rows.length;
    if (rows.length === 0) out.problems.push("The Habits list is empty.");
  } catch (err) {
    out.problems.push("The Habits list could not be opened: " + err.message);
  }
  return out;
}
