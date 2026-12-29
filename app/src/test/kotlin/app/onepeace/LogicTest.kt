package app.onepeace

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class LogicTest {

    // ---------- Days ----------

    @Test fun `before 4 am still counts as the day before`() {
        assertEquals(LocalDate.of(2026, 12, 29), Days.dayFor(LocalDateTime.of(2026, 12, 30, 1, 30), 4))
        assertEquals(LocalDate.of(2026, 12, 29), Days.dayFor(LocalDateTime.of(2026, 12, 30, 3, 59), 4))
        assertEquals(LocalDate.of(2026, 12, 30), Days.dayFor(LocalDateTime.of(2026, 12, 30, 4, 0), 4))
        assertEquals(LocalDate.of(2026, 12, 31), Days.dayFor(LocalDateTime.of(2027, 1, 1, 0, 10), 4))
        assertEquals(LocalDate.of(2026, 12, 30), Days.dayFor(LocalDateTime.of(2026, 12, 30, 0, 10), 0))
    }

    @Test fun `day titles match Log Pose page names`() {
        assertEquals("Wed 30 Dec", Days.title(LocalDate.of(2026, 12, 30)))
        assertEquals("Fri 1 Jan", Days.title(LocalDate.of(2027, 1, 1)))
        assertEquals("6:35 am", Days.clock(6, 35))
        assertEquals("12:05 am", Days.clock(0, 5))
        assertEquals("8:00 pm", Days.clock(20, 0))
    }

    // ---------- Habits ----------

    private fun habit(id: String, group: String = "Morning", order: Double = 1.0, prop: String? = "p-$id") =
        Habit(id = id, rowId = "r-$id", propId = prop, name = id, group = group, order = order)

    @Test fun `a habit shows only on its days and only while active`() {
        val weekly = habit("plan").apply { days = listOf("Mon"); activeFrom = "2026-10-21" }
        assertTrue(weekly.activeOn(LocalDate.of(2026, 12, 28)))      // a Monday
        assertFalse(weekly.activeOn(LocalDate.of(2026, 12, 29)))
        assertFalse(weekly.activeOn(LocalDate.of(2026, 10, 19)))     // a Monday before it began
        val retired = habit("old").apply { retiredOn = "2026-12-20" }
        assertTrue(retired.activeOn(LocalDate.of(2026, 12, 19)))     // still counts for the days it was active
        assertFalse(retired.activeOn(LocalDate.of(2026, 12, 20)))
    }

    @Test fun `habits survive being saved and loaded`() {
        val h = habit("water").apply { days = listOf("Mon", "Fri"); bounty = 2.0; retiredOn = "2026-12-01" }
        assertEquals(h, Habit.fromJson(JSONObject(h.toJson().toString())))
        val fresh = Habit(id = "new-1", name = "Stretch", group = "Morning")
        assertNull(Habit.fromJson(JSONObject(fresh.toJson().toString())).propId)
    }

    // ---------- A day and what is sent ----------

    @Test fun `only what changed is sent, in the shapes the Worker expects`() {
        val water = habit("water")
        val day = DayData("2026-12-30")
        day.setTick(water, true)
        day.setText("Grateful 1", "  A quiet walk ")
        day.setMoodTo(-1)
        day.setEnergyTo(2)
        day.setFeltTo(listOf("⚡ Restless"))
        day.setDone(1, true)
        day.setWoke("2026-12-30T06:35:00+11:00")
        val (props, sent) = day.changes(listOf(water))
        assertEquals(7, sent.size)
        assertEquals(true, props.getJSONObject("p-water").getBoolean("v"))
        assertEquals("checkbox", props.getJSONObject("p-water").getString("t"))
        assertEquals("A quiet walk", props.getJSONObject("Grateful 1").getString("v"))
        assertEquals("-1 A bit low", props.getJSONObject("Mood").getString("v"))
        assertEquals("Low", props.getJSONObject("Energy").getString("v"))
        assertEquals("⚡ Restless", props.getJSONObject("Felt").getJSONArray("v").getString(0))
        assertEquals(true, props.getJSONObject("Done #2").getBoolean("v"))
        assertEquals("2026-12-30T06:35:00+11:00", props.getJSONObject("Woke up").getString("v"))
        assertFalse(props.has("Today"))
    }

    @Test fun `a tick for a habit not yet in Notion waits, and is not lost`() {
        val fresh = Habit(id = "new-1", name = "Stretch", group = "Morning")
        val day = DayData("2026-12-30")
        day.setTick(fresh, true)
        var (props, sent) = day.changes(listOf(fresh))
        assertEquals(0, props.length())
        assertTrue(sent.isEmpty())
        assertTrue("tick:new-1" in day.dirty)
        fresh.propId = "abc"                      // the habit has now been added in Notion
        day.changes(listOf(fresh)).let { props = it.first; sent = it.second }
        assertEquals(true, props.getJSONObject("abc").getBoolean("v"))
    }

    @Test fun `clearing mood sends an empty value, not nothing`() {
        val day = DayData("2026-12-30")
        day.setMoodTo(null)
        val (props, _) = day.changes(emptyList())
        assertTrue(props.getJSONObject("Mood").isNull("v"))
    }

    @Test fun `what Notion holds never overwrites something still waiting to be sent`() {
        val water = habit("water")
        val pray = habit("pray")
        val day = DayData("2026-12-30")
        day.setTick(water, true)                  // ticked on the phone with no signal
        day.setText("Grateful 1", "Mine")
        val remote = JSONObject().put("id", "page-1").put("props", JSONObject()
            .put("💧 Water", JSONObject().put("id", "p-water").put("t", "checkbox").put("v", false))
            .put("🙏 Pray", JSONObject().put("id", "p-pray").put("t", "checkbox").put("v", true))
            .put("Grateful 1", JSONObject().put("id", "g1").put("t", "text").put("v", "Theirs"))
            .put("Grateful 2", JSONObject().put("id", "g2").put("t", "text").put("v", "From Notion"))
            .put("Mood", JSONObject().put("id", "m").put("t", "select").put("v", "+1 A bit up"))
            .put("Energy", JSONObject().put("id", "e").put("t", "select").put("v", JSONObject.NULL))
            .put("Felt", JSONObject().put("id", "f").put("t", "multi").put("v", JSONArray(listOf("😴 Sluggish"))))
            .put("Done #3", JSONObject().put("id", "d3").put("t", "checkbox").put("v", true)))
        day.mergeRemote(remote, listOf(water, pray))
        assertEquals("page-1", day.pageId)
        assertTrue(day.ticked(water))             // kept: still waiting to be sent
        assertTrue(day.ticked(pray))              // taken from Notion
        assertEquals("Mine", day.text["Grateful 1"])
        assertEquals("From Notion", day.text["Grateful 2"])
        assertEquals(1, day.mood)
        assertNull(day.energy)
        assertEquals(listOf("😴 Sluggish"), day.felt.toList())
        assertTrue(day.done[2])
    }

    @Test fun `a day survives being saved and loaded, waiting changes included`() {
        val water = habit("water")
        val day = DayData("2026-12-30").apply {
            pageId = "page-1"; setTick(water, true); setText("Today", "Long day."); setMoodTo(0); setEnergyTo(3)
            setFeltTo(listOf("😰 Anxious")); setDone(0, true); setBed("2026-12-30T22:40:00+11:00"); setSleep(7.5); closeout = true
        }
        val back = DayData.fromJson(JSONObject(day.toJson().toString()))
        assertEquals(day.toJson().toString(), back.toJson().toString())
        assertEquals(day.dirty, back.dirty)
        assertTrue(back.journalDone)
    }

    @Test fun `long text is cut to fit a Notion field`() {
        val long = "word ".repeat(600)
        assertTrue(DayData.clip(long).length <= 1900)
        assertTrue(DayData.clip(long).endsWith("(the rest is in the page below)"))
        assertEquals("short", DayData.clip("short"))
    }

    @Test fun `catch-up says what is left for a day`() {
        val a = habit("a"); val b = habit("b")
        val date = LocalDate.of(2026, 12, 29)
        assertEquals("Nothing logged", statusOf(null, listOf(a, b), date).words)
        val day = DayData(date.toString())
        day.setTick(a, true)
        assertEquals("1 habit and the night journal left", statusOf(day, listOf(a, b), date).words)
        day.setTick(b, true)
        assertEquals("Night journal left", statusOf(day, listOf(a, b), date).words)
        day.closeout = true
        assertTrue(statusOf(day, listOf(a, b), date).allDone)
    }

    @Test fun `sleep is bedtime to wake-up, across midnight`() {
        assertEquals(7.5, sleepHours("2026-12-29T23:05:00+11:00", "2026-12-30T06:35:00+11:00")!!, 0.001)
        assertEquals(6.0, sleepHours("2026-12-30T00:30:00+11:00", "2026-12-30T06:30:00+11:00")!!, 0.001)
        assertNull(sleepHours(null, "2026-12-30T06:35:00+11:00"))
        assertNull(sleepHours("2026-12-28T23:00:00+11:00", "2026-12-30T06:35:00+11:00"))   // a missed night in between
    }

    // ---------- Cutting a recording into pieces ----------

    private val perSecond = Chunker.RATE / Chunker.WINDOW

    /** Loudness for a made-up recording: (seconds, level) stretches one after another. */
    private fun loud(vararg stretches: Pair<Double, Float>): FloatArray {
        val out = ArrayList<Float>()
        for ((seconds, level) in stretches) repeat((seconds * perSecond).toInt()) { out += level }
        return out.toFloatArray()
    }

    @Test fun `a short recording is one piece`() {
        val pieces = Chunker.cut(loud(12.0 to 2000f), listOf(0))
        assertEquals(1, pieces.size)
        assertEquals(0L, pieces[0].start)
        assertEquals(12L * Chunker.RATE, pieces[0].end)
        assertFalse(pieces[0].quiet)
    }

    @Test fun `long recordings are cut at a pause, into pieces of 30 seconds or less, with nothing lost`() {
        val l = loud(26.0 to 2000f, 0.6 to 20f, 30.0 to 2000f, 0.5 to 20f, 20.0 to 2000f)
        val pieces = Chunker.cut(l, listOf(0))
        assertTrue(pieces.size >= 3)
        assertEquals(0L, pieces.first().start)
        assertEquals(l.size.toLong() * Chunker.WINDOW, pieces.last().end)
        for (i in 1 until pieces.size) assertEquals(pieces[i - 1].end, pieces[i].start)       // no gaps, no overlap
        for (p in pieces) assertTrue((p.end - p.start) <= 30L * Chunker.RATE)
        // The first cut falls inside the pause at 26 s, not mid-word.
        val firstCut = pieces[0].end / Chunker.RATE.toDouble()
        assertTrue("cut at $firstCut", firstCut in 26.0..26.6)
    }

    @Test fun `pieces always break where the next question began`() {
        val l = loud(10.0 to 2000f, 10.0 to 2000f, 45.0 to 2000f)
        val marks = listOf(0, 10 * perSecond, 20 * perSecond)
        val pieces = Chunker.cut(l, marks)
        assertEquals(listOf(0, 1, 2, 2), pieces.map { it.section })
        assertEquals(10L * Chunker.RATE, pieces[0].end)
        assertEquals(20L * Chunker.RATE, pieces[1].end)
    }

    @Test fun `near-silent pieces are dropped, quiet speech is kept`() {
        val l = loud(8.0 to 30f, 8.0 to 1500f, 8.0 to 25f)
        val pieces = Chunker.cut(l, listOf(0, 8 * perSecond, 16 * perSecond))
        assertEquals(listOf(true, false, true), pieces.map { it.quiet })
        // Speech well above a noisy background still counts as speech.
        val noisy = loud(10.0 to 400f, 10.0 to 3000f)
        assertEquals(listOf(true, false), Chunker.cut(noisy, listOf(0, 10 * perSecond)).map { it.quiet })
    }

    @Test fun `loudness is measured per 20 ms window`() {
        val samples = ShortArray(Chunker.WINDOW * 2) { i -> if (i < Chunker.WINDOW) 0 else 1000 }
        val l = Chunker.loudness(samples)
        assertEquals(2, l.size)
        assertEquals(0f, l[0], 0.01f)
        assertEquals(1000f, l[1], 0.5f)
    }

    // ---------- From words to entries ----------

    @Test fun `stock phrases that speech-to-text invents for silence are dropped`() {
        assertEquals("", usable(" Thank you. "))
        assertEquals("", usable("Thanks for watching."))
        assertEquals("Thank you to my sister for dinner.", usable("Thank you to my sister for dinner."))
        val pieces = listOf(Piece(0, 0, 10, "Good coffee."), Piece(0, 10, 20, "Thank you."), Piece(1, 20, 30, null, quiet = true), Piece(1, 30, 40, "Steady."))
        assertEquals(listOf("Good coffee.", "Steady."), sectionTexts(pieces, 2))
    }

    @Test fun `with no next-question taps the whole recording goes to the suggester as one block`() {
        val one = extractRequest(listOf("Everything I said."), listOf("gratitude"), listOf("A", "", ""), FELT_DEFAULT)
        assertEquals("all", one.getJSONArray("sections").getJSONObject(0).getString("q"))
        val stepped = extractRequest(listOf("Coffee.", "", "Call mum."), listOf("gratitude", "top3done", "tomorrow"), listOf("A", "B", "C"), FELT_DEFAULT)
        val sections = stepped.getJSONArray("sections")
        assertEquals(2, sections.length())                                 // the empty answer is left out
        assertEquals("gratitude", sections.getJSONObject(0).getString("q"))
        assertEquals("tomorrow", sections.getJSONObject(1).getString("q"))
        assertEquals("night", stepped.getString("kind"))
    }

    @Test fun `a tap during the walk beats what the suggester heard`() {
        val e = NightEntries()
        e.mood = 2                                                          // tapped
        e.takeSuggestions(JSONObject().put("gratitudes", JSONArray(listOf("Coffee", "Sun"))).put("tomorrow", JSONArray(listOf("Call mum")))
            .put("done", JSONArray(listOf(true, false, JSONObject.NULL))).put("mood", -1).put("energy", 2).put("felt", JSONArray(listOf("😴 Sluggish"))))
        assertEquals(2, e.mood)
        assertEquals(2, e.energy)
        assertEquals(listOf("Coffee", "Sun", ""), e.gratitudes.toList())
        assertEquals(listOf(true, false, null), e.done.toList())
        assertEquals(listOf("😴 Sluggish"), e.felt.toList())
    }

    @Test fun `odd answers from the suggester are ignored`() {
        val e = NightEntries()
        e.takeSuggestions(JSONObject().put("mood", 9).put("energy", 0).put("gratitudes", "lots"))
        assertNull(e.mood); assertNull(e.energy)
        assertEquals(listOf("", "", ""), e.gratitudes.toList())
    }

    @Test fun `saving the night marks only what changed, and closes out the day`() {
        val day = DayData("2026-12-30")
        day.text["Grateful 1"] = "Coffee"                                   // already in Notion
        val e = NightEntries().also { it.takeDay(day) }
        e.gratitudes[1] = "Sun"; e.tomorrow[0] = "Call mum"; e.done[0] = true; e.mood = 0; e.energy = 3; e.talk = "A long day."
        e.saveTo(day)
        assertEquals(setOf("text:Grateful 2", "text:Tomorrow #1", "done:0", "mood", "energy", "text:Today"), day.dirty)
        assertTrue(day.closeout)
        assertTrue(day.journalDone)
        val back = NightEntries.fromJson(JSONObject(e.toJson().toString()))
        assertEquals(e.toJson().toString(), back.toJson().toString())
    }

    // ---------- A recording ----------

    @Test fun `a recording says plainly whether it is whole`() {
        val s = Session("a", "2026-12-30", "night")
        assertEquals(Verdict.EMPTY, s.verdict)
        s.frames = 600L * Chunker.RATE; s.clockMs = 600_500
        assertEquals(Verdict.WHOLE, s.verdict)
        s.clockMs = 660_000                                                 // a minute of audio never arrived
        assertEquals(Verdict.GAPS, s.verdict)
        assertEquals(60_000, s.missingMs)
        s.clockMs = 600_000; s.zeroFrames = 30L * Chunker.RATE              // Android muted the microphone
        assertEquals(Verdict.SILENT, s.verdict)
    }

    @Test fun `a recording survives being saved and loaded part-way`() {
        val s = Session("a", "2026-12-30", "night").apply {
            state = "RECORDED"; frames = 1000; clockMs = 62; marks += listOf(0L, 400L)
            pieces = mutableListOf(Piece(0, 0, 400, "Coffee."), Piece(1, 400, 1000, null))
            entries.mood = 1
        }
        val back = Session.fromJson(JSONObject(s.toJson().toString()))
        assertEquals(s.toJson().toString(), back.toJson().toString())
        assertEquals(1, back.piecesDone)
        assertFalse(back.transcribed)
        back.pieces!![1].text = "Yes, all three."
        assertTrue(back.transcribed)
        assertEquals("Three good things: Coffee.\n\nToday's top 3 done?: Yes, all three.", back.transcript())
    }

    @Test fun `the open talk is the last part when questions were stepped through, else everything`() {
        val all = Session("a", "2026-12-30", "night").apply { marks += 0L; pieces = mutableListOf(Piece(0, 0, 10, "One."), Piece(0, 10, 20, "Two.")) }
        assertEquals("One. Two.", all.talkText())
        val stepped = Session("b", "2026-12-30", "night").apply {
            marks += listOf(0L, 10L, 20L, 30L, 40L, 50L, 60L)
            pieces = (0..6).map { Piece(it, it * 10L, it * 10L + 10, if (it == 6) "The day itself." else "Answer $it.") }.toMutableList()
        }
        assertEquals("The day itself.", stepped.talkText())
    }

    @Test fun `the nudge is due at the next 8 pm`() {
        assertEquals(LocalDateTime.of(2026, 12, 30, 20, 0), Nudge.nextTime(LocalDateTime.of(2026, 12, 30, 9, 0), 20 * 60))
        assertEquals(LocalDateTime.of(2026, 12, 31, 20, 0), Nudge.nextTime(LocalDateTime.of(2026, 12, 30, 20, 0), 20 * 60))
        assertEquals(LocalDateTime.of(2026, 12, 31, 20, 0), Nudge.nextTime(LocalDateTime.of(2026, 12, 30, 23, 30), 20 * 60))
    }

    @Test fun `display helpers`() {
        assertEquals("Anxious", plainName("😰 Anxious"))
        assertEquals("1:15", Fmt.clock(75_000))
        assertEquals("1:02:03", Fmt.clock(3_723_000))
        assertEquals("1 minute", Fmt.minutes(60_000))
    }
}
