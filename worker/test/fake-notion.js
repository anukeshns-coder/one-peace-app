// A small stand-in for Notion, strict about the things the Worker relies on.
// It keeps data sources (with a schema) and pages in memory.

let counter = 0;
const newId = (prefix) => `${prefix}-${++counter}`;

export function makeFakeNotion() {
  const sources = new Map(); // id -> { properties: { name: { id, type, ... } } }
  const pages = new Map();   // id -> { id, parent, properties: { name: value }, children: [] }
  const log = [];

  function addSource(id, props) {
    const properties = {};
    for (const [name, type] of Object.entries(props)) properties[name] = { id: newId("prop"), type, [type]: {} };
    sources.set(id, { properties });
  }

  function view(page) {
    const schema = sources.get(page.parent).properties;
    const properties = {};
    for (const [name, def] of Object.entries(schema)) {
      const stored = page.values[def.id];
      properties[name] = { id: def.id, type: def.type, [def.type]: stored ?? empty(def.type) };
    }
    return { object: "page", id: page.id, properties };
  }

  function empty(type) {
    return { checkbox: false, rich_text: [], title: [], select: null, multi_select: [], number: null, date: null, relation: [] }[type];
  }

  function setValues(page, properties) {
    const schema = sources.get(page.parent).properties;
    for (const [key, value] of Object.entries(properties)) {
      const def = schema[key] || Object.values(schema).find((d) => d.id === key);
      if (!def) throw fail(400, "validation_error", `${key} is not a property that exists.`);
      if (!(def.type in value)) throw fail(400, "validation_error", `${key} is expected to be ${def.type}.`);
      let v = value[def.type];
      if (def.type === "rich_text" || def.type === "title") {
        for (const piece of v) if (piece.text.content.length > 2000) throw fail(400, "validation_error", "text too long");
        v = v.map((piece) => ({ ...piece, plain_text: piece.text.content }));
      }
      page.values[def.id] = v;
    }
  }

  function fail(status, code, message) {
    const e = new Error(message);
    e.status = status;
    e.code = code;
    return e;
  }

  function matches(page, filter) {
    if (!filter) return true;
    if (filter.and) return filter.and.every((f) => matches(page, f));
    const def = sources.get(page.parent).properties[filter.property];
    const start = page.values[def.id]?.start?.slice(0, 10);
    if (filter.date.equals) return start === filter.date.equals;
    if (filter.date.on_or_after) return !!start && start >= filter.date.on_or_after;
    if (filter.date.on_or_before) return !!start && start <= filter.date.on_or_before;
    throw fail(400, "validation_error", "filter not supported by the fake");
  }

  async function fetcher(url, init) {
    const path = new URL(url).pathname.replace("/v1", "");
    const method = init.method;
    const body = init.body ? JSON.parse(init.body) : undefined;
    log.push({ method, path, body });
    try {
      if (!String(init.headers.authorization).startsWith("Bearer good")) throw fail(401, "unauthorized", "API token is invalid.");
      const out = route(method, path, body);
      return new Response(JSON.stringify(out), { status: 200 });
    } catch (e) {
      return new Response(JSON.stringify({ object: "error", code: e.code || "internal", message: e.message }), { status: e.status || 500 });
    }
  }

  function route(method, path, body) {
    let m;
    if (path === "/users/me") return { object: "user" };
    if ((m = /^\/data_sources\/([^/]+)$/.exec(path))) {
      const source = sources.get(m[1]);
      if (!source) throw fail(404, "object_not_found", "no such data source");
      if (method === "PATCH") {
        for (const [key, change] of Object.entries(body.properties)) {
          if (change === null) throw fail(400, "fake_refuses", "The app must never remove a field");
          const existingName = source.properties[key] ? key : Object.keys(source.properties).find((n) => source.properties[n].id === key);
          if (existingName) {
            if (change.name && change.name !== existingName) {
              if (source.properties[change.name]) throw fail(400, "validation_error", "name already used");
              source.properties[change.name] = source.properties[existingName];
              delete source.properties[existingName];
            }
          } else {
            source.properties[key] = { id: newId("prop"), type: change.type, [change.type]: {} };
          }
        }
      }
      return { object: "data_source", id: m[1], properties: source.properties };
    }
    if ((m = /^\/data_sources\/([^/]+)\/query$/.exec(path))) {
      if (!sources.has(m[1])) throw fail(404, "object_not_found", "no such data source");
      let list = [...pages.values()].filter((p) => p.parent === m[1] && matches(p, body.filter));
      for (const sort of body.sorts || []) {
        const def = sources.get(m[1]).properties[sort.property];
        const key = (p) => (def.type === "date" ? p.values[def.id]?.start ?? "" : p.values[def.id] ?? 0);
        list.sort((a, b) => (key(a) < key(b) ? -1 : key(a) > key(b) ? 1 : 0));
      }
      return { results: list.slice(0, body.page_size || 100).map(view), has_more: false };
    }
    if (path === "/pages" && method === "POST") {
      const parent = body.parent.data_source_id;
      if (!sources.has(parent)) throw fail(404, "object_not_found", "no such data source");
      const page = { id: newId("page"), parent, values: {}, children: [] };
      setValues(page, body.properties);
      pages.set(page.id, page);
      return view(page);
    }
    if ((m = /^\/pages\/([^/]+)$/.exec(path)) && method === "PATCH") {
      const page = pages.get(m[1]);
      if (!page) throw fail(404, "object_not_found", "no such page");
      setValues(page, body.properties);
      return view(page);
    }
    if ((m = /^\/blocks\/([^/]+)\/children$/.exec(path))) {
      const page = pages.get(m[1]);
      if (!page) throw fail(404, "object_not_found", "no such page");
      if (method === "PATCH") {
        for (const child of body.children) {
          for (const piece of child[child.type].rich_text) {
            if (piece.text.content.length > 2000) throw fail(400, "validation_error", "text too long");
            piece.plain_text = piece.text.content;
          }
          page.children.push(child);
        }
      }
      return { results: page.children, has_more: false };
    }
    throw fail(404, "not_found", `fake has no ${method} ${path}`);
  }

  /** What a page holds, by property name, as plain values. */
  function read(pageId) {
    const page = pages.get(pageId);
    const out = {};
    for (const [name, def] of Object.entries(sources.get(page.parent).properties)) {
      const v = page.values[def.id];
      if (v === undefined) continue;
      out[name] = def.type === "rich_text" || def.type === "title" ? v.map((p) => p.plain_text).join("")
        : def.type === "select" ? v?.name ?? null
        : def.type === "multi_select" ? v.map((o) => o.name)
        : def.type === "date" ? v?.start ?? null
        : def.type === "relation" ? v.map((r) => r.id)
        : v;
    }
    return out;
  }

  return { fetcher, addSource, sources, pages, log, read };
}
