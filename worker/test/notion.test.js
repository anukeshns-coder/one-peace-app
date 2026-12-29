import test from "node:test";
import assert from "node:assert/strict";
import { makeFakeNotion } from "./fake-notion.js";
import { saveDay, readDays, addJournal, readHabits, changeHabit, check, paragraphs, plainName, previousDate, toNotionValue } from "../src/notion.js";
import { checkNight, moodFromWords, energyFromWords } from "../src/extract.js";

const env = { NOTION_TOKEN: "good-token" };
const space = { practice: true, logPose: "lp", habits: "hb", captain: "" };

function setUp() {
  const notion = makeFakeNotion();
  notion.addSource("lp", {
    Day: "title", Date: "date", "Previous day": "relation", "Grateful 1": "rich_text", Today: "rich_text",
    Mood: "select", Felt: "multi_select", "Woke up": "date", "Sleep (hrs)": "number",
    "💧 3 handfuls of water": "checkbox", "🙏 Pray": "checkbox", "Done #1": "checkbox",
  });
  notion.addSource("hb", {
    Habit: "title", Group: "select", Order: "number", "Bounty value": "number", "Which days": "multi_select",
    "Active from": "date", "Retired on": "date",
  });
  return notion;
}

const idOf = (notion, source, name) => notion.sources.get(source).properties[name].id;

test("saving a day makes its page once, links the day before, and later saves update it", async () => {
  const notion = setUp();
  const water = idOf(notion, "lp", "💧 3 handfuls of water");
  const a = await saveDay(env, space, { date: "2026-12-29", title: "Tue 29 Dec", props: { [water]: { t: "checkbox", v: true } } }, notion.fetcher);
  assert.equal(a.created, true);
  const b = await saveDay(env, space, {
    date: "2026-12-30", title: "Wed 30 Dec",
    props: { "Grateful 1": { t: "text", v: "A quiet walk" }, Mood: { t: "select", v: "0 Steady" }, Felt: { t: "multi", v: ["⚡ Restless"] },
      "Woke up": { t: "date", v: "2026-12-30T06:35:00+11:00" }, "Sleep (hrs)": { t: "number", v: 7.5 } },
  }, notion.fetcher);
  assert.equal(b.created, true);
  assert.deepEqual(notion.read(b.pageId)["Previous day"], [a.pageId]);
  assert.equal(notion.read(b.pageId).Day, "Wed 30 Dec");

  // A second save for the same date, without the page id, finds the same page.
  const c = await saveDay(env, space, { date: "2026-12-30", props: { "Done #1": { t: "checkbox", v: true } } }, notion.fetcher);
  assert.equal(c.pageId, b.pageId);
  assert.equal(c.created, false);
  const saved = notion.read(b.pageId);
  assert.equal(saved["Done #1"], true);
  assert.equal(saved["Grateful 1"], "A quiet walk");   // earlier fields are untouched
  assert.equal(saved.Mood, "0 Steady");
  assert.equal(notion.pages.size, 2);

  // With a remembered page id it goes straight there.
  const before = notion.log.length;
  await saveDay(env, space, { date: "2026-12-30", pageId: b.pageId, props: { Mood: { t: "select", v: null } } }, notion.fetcher);
  assert.equal(notion.log.length - before, 1);
  assert.equal(notion.read(b.pageId).Mood, null);

  // A remembered page that has gone is looked up again by date.
  const d = await saveDay(env, space, { date: "2026-12-30", pageId: "gone", props: { "Done #1": { t: "checkbox", v: false } } }, notion.fetcher);
  assert.equal(d.pageId, b.pageId);
});

test("reading days gives one entry per date with simple values", async () => {
  const notion = setUp();
  await saveDay(env, space, { date: "2026-12-28", props: { "Grateful 1": { t: "text", v: "x" } } }, notion.fetcher);
  await saveDay(env, space, { date: "2026-12-30", props: { "🙏 Pray": { t: "checkbox", v: true } } }, notion.fetcher);
  const days = await readDays(env, space, "2026-12-27", "2026-12-30", notion.fetcher);
  assert.deepEqual(days.map((d) => d.date), ["2026-12-28", "2026-12-30"]);
  assert.equal(days[1].props["🙏 Pray"].v, true);
  assert.equal(days[1].props["🙏 Pray"].id, idOf(notion, "lp", "🙏 Pray"));
  assert.equal(days[0].props["Grateful 1"].v, "x");
  await assert.rejects(() => readDays(env, space, "yesterday", "2026-12-30", notion.fetcher));
});

test("a spoken journal is added once, in pieces Notion accepts", async () => {
  const notion = setUp();
  const { pageId } = await saveDay(env, space, { date: "2026-12-30", props: {} }, notion.fetcher);
  const long = ("This is a sentence about the day. ".repeat(200)).trim();
  const first = await addJournal(env, space, { pageId, heading: "Journal, spoken 9:14 pm", text: long }, notion.fetcher);
  const again = await addJournal(env, space, { pageId, heading: "Journal, spoken 9:14 pm", text: long }, notion.fetcher);
  assert.equal(first.added, true);
  assert.equal(again.added, false);
  const blocks = notion.pages.get(pageId).children;
  assert.equal(blocks[0].type, "heading_3");
  assert.ok(blocks.length > 3);
  const joined = blocks.slice(1).map((b) => b.paragraph.rich_text[0].text.content).join(" ");
  assert.equal(joined, long);
});

test("habits: seed, read, add, rename, retire. No tick box or old tick is ever lost", async () => {
  const notion = setUp();
  const water = idOf(notion, "lp", "💧 3 handfuls of water");
  const day = await saveDay(env, space, { date: "2026-12-01", props: { [water]: { t: "checkbox", v: true } } }, notion.fetcher);

  const seeded = await changeHabit(env, space, { op: "seed", habits: [
    { name: "3 handfuls of water", propName: "💧 3 handfuls of water", group: "Morning", order: 1, bounty: 1, days: [] },
    { name: "Pray", propName: "🙏 Pray", group: "Morning", order: 2, bounty: 1, days: [] },
  ] }, notion.fetcher);
  assert.equal(seeded.made, 2);
  await assert.rejects(() => changeHabit(env, space, { op: "seed", habits: [] }, notion.fetcher), /already has rows/);

  let { habits } = await readHabits(env, space, notion.fetcher);
  assert.deepEqual(habits.map((h) => h.name), ["3 handfuls of water", "Pray"]);
  assert.equal(habits[0].propId, water);

  // Add
  const added = await changeHabit(env, space, { op: "add", name: "Stretch", group: "Morning", order: 3, bounty: 1, days: ["Mon", "Wed"], activeFrom: "2026-12-30" }, notion.fetcher);
  assert.ok(notion.sources.get("lp").properties.Stretch);
  assert.equal(notion.sources.get("lp").properties.Stretch.type, "checkbox");

  // Rename keeps the emoji mark, the id, and the old tick
  const renamed = await changeHabit(env, space, { op: "rename", rowId: habits[0].rowId, propId: water, name: "Big glass of water" }, notion.fetcher);
  assert.equal(renamed.propName, "💧 Big glass of water");
  assert.equal(idOf(notion, "lp", "💧 Big glass of water"), water);
  assert.equal(notion.read(day.pageId)["💧 Big glass of water"], true);

  // Retire only writes a date on the Habits row
  const schemaBefore = JSON.stringify(notion.sources.get("lp").properties);
  await changeHabit(env, space, { op: "update", rowId: habits[1].rowId, retiredOn: "2026-12-30" }, notion.fetcher);
  assert.equal(JSON.stringify(notion.sources.get("lp").properties), schemaBefore);

  ({ habits } = await readHabits(env, space, notion.fetcher));
  assert.deepEqual(habits.map((h) => [h.name, h.retiredOn, !!h.propId]), [
    ["Big glass of water", null, true], ["Pray", "2026-12-30", true], ["Stretch", null, true],
  ]);
  assert.equal(habits[2].propId, added.propId);
  assert.deepEqual(habits[2].days, ["Mon", "Wed"]);

  // Nothing the Worker sent asked Notion to remove a field.
  for (const entry of notion.log) {
    if (entry.method === "PATCH" && entry.path.startsWith("/data_sources/")) {
      for (const v of Object.values(entry.body.properties)) assert.notEqual(v, null);
    }
  }
});

test("adding a habit whose name is taken by another kind of field is refused", async () => {
  const notion = setUp();
  await assert.rejects(() => changeHabit(env, space, { op: "add", name: "Mood", group: "Morning" }, notion.fetcher), /already has a field/);
});

test("the check reports what is missing", async () => {
  const notion = setUp();
  const out = await check(env, space, notion.fetcher);
  assert.equal(out.notion, true);
  assert.equal(out.habitCount, 0);
  assert.ok(out.problems.some((p) => p.includes("Habits list is empty")));
  assert.ok(out.problems.some((p) => p.includes("Energy")));
  const bad = await check({ NOTION_TOKEN: "wrong" }, space, notion.fetcher);
  assert.equal(bad.notion, false);
});

test("small helpers", () => {
  assert.equal(plainName("🗺️ Weekly plan (Mon)"), "Weekly plan (Mon)");
  assert.equal(plainName("Smallest promise"), "Smallest promise");
  assert.equal(previousDate("2027-01-01"), "2026-12-31");
  assert.deepEqual(paragraphs("One.\n\nTwo."), ["One.", "Two."]);
  assert.throws(() => toNotionValue({ t: "formula", v: "x" }));
  assert.deepEqual(toNotionValue({ t: "select", v: null }), { select: null });
});

test("the model's answer is checked before the app sees it", () => {
  const body = { feltOptions: ["😰 Anxious", "⚡ Restless", "🫥 Flat / numb"] };
  const good = checkNight({
    gratitudes: ["The walk", " ", "unknown", "Lunch with a friend", "A fourth"], done: ["yes", "no", "unknown"],
    tomorrow: ["Call the plumber"], mood: "-1", energy: "Low", felt: ["restless", "Flat / numb", "Hungry", "⚡ Restless"],
  }, body);
  assert.deepEqual(good, {
    gratitudes: ["The walk", "Lunch with a friend", "A fourth"], done: [true, false, null], tomorrow: ["Call the plumber"],
    mood: -1, energy: 2, felt: ["⚡ Restless", "🫥 Flat / numb"],
  });
  const junk = checkNight({ gratitudes: "lots", done: "yes", mood: "7", energy: "buzzing", felt: null }, body);
  assert.deepEqual(junk, { gratitudes: [], done: [null, null, null], tomorrow: [], mood: null, energy: null, felt: [] });
  assert.deepEqual(checkNight(null, body).done, [null, null, null]);
});

test("short spoken answers for mood and energy are read by plain rules", () => {
  assert.equal(moodFromWords("A bit up."), 1);
  assert.equal(moodFromWords("um, a bit low today"), -1);
  assert.equal(moodFromWords("Steady"), 0);
  assert.equal(moodFromWords("very low"), -3);
  assert.equal(moodFromWords("pretty high"), 2);
  assert.equal(moodFromWords("purple"), null);
  assert.equal(moodFromWords("well it started low then by lunch it was up and after that it was sort of all over the place really"), null);
  assert.equal(energyFromWords("Low."), 2);
  assert.equal(energyFromWords("normal I guess"), 3);
  assert.equal(energyFromWords("very high"), 5);
  const out = checkNight({ mood: "unknown", energy: "unknown" }, { sections: [{ q: "mood", text: "A bit up." }, { q: "energy", text: "low" }] });
  assert.equal(out.mood, 1);
  assert.equal(out.energy, 2);
});

test("a Log Pose copy with no link fields still gets its day page", async () => {
  const notion = makeFakeNotion();
  notion.addSource("lp", { Day: "title", Date: "date", "Grateful 1": "rich_text" });
  await saveDay(env, space, { date: "2026-12-29", props: {} }, notion.fetcher);
  const b = await saveDay(env, { ...env }, { ...space, captain: "cap" } && space, { date: "2026-12-30", title: "Wed 30 Dec", props: { "Grateful 1": { t: "text", v: "x" } } }, notion.fetcher);
  assert.equal(b.created, true);
  assert.equal(notion.read(b.pageId)["Grateful 1"], "x");
  assert.equal(notion.pages.size, 2);
});
