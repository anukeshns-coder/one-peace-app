package app.onepeace

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.util.UUID

/** What to say about a recording: whole, or plainly what is missing. Never colour alone. */
fun verdictLine(look: Look, s: Session): View {
    val length = Fmt.clock(s.audioMs)
    return when {
        s.recovered -> look.status(Icon.Kind.ALERT, Ink.AMBER, "The app closed during this recording. The $length saved before that is here.")
        s.verdict == Verdict.WHOLE -> look.status(Icon.Kind.TICK, Ink.BLUE, "Recording whole, $length")
        s.verdict == Verdict.GAPS -> look.status(Icon.Kind.ALERT, Ink.AMBER, "About ${Fmt.minutes(s.missingMs)} of audio is missing. $length was saved.")
        s.verdict == Verdict.SILENT -> look.status(Icon.Kind.ALERT, Ink.AMBER, "The phone muted the microphone for part of this ($length saved).")
        else -> look.status(Icon.Kind.ALERT, Ink.AMBER, "Nothing was recorded.")
    }
}

/**
 * The night walk. One recording runs the whole time. "Next question" notes where each
 * answer starts, but it is optional: with the phone in a pocket, just keep talking and
 * the words are sorted into entries afterwards.
 */
class NightScreen(act: MainActivity, private val date: LocalDate) : Screen(act) {

    private var timer: TextView? = null
    private var wave: WaveView? = null
    private var seenChanges = Recorder.changes
    private var sessionId: String? = Recorder.session?.id

    private val live: Session? get() = Recorder.session?.takeIf { it.kind == "night" }

    override fun build(): View {
        timer = null; wave = null
        val s = live
        val index = if (s == null) 0 else (s.marks.size - 1).coerceIn(0, QUESTIONS.size - 1)
        val passed = if (s == null) 0 else index.coerceAtMost(GUIDED)

        val frame = FrameLayout(act)
        frame.addView(SceneView(act).apply { night = true; lanterns = GUIDED; lit = passed }, FrameLayout.LayoutParams(MATCH_PARENT, look.dp(if (s == null) 192 else 240)))
        val words = look.column().apply { setPadding(0, look.dp(4), look.dp(16), 0) }
        words.addView(look.backHeader("Night walk") { leave() })
        val under = look.column().apply { setPadding(look.dp(16), 0, 0, 0) }
        under.addView(look.text(if (s == null) Days.longTitle(date) else "$passed of $GUIDED questions done", 14f, Ink.TEXT))
        if (s != null) {
            timer = look.text(Fmt.clock(s.clockMs), 44f, Ink.TEXT, look.bold)
            under.addView(timer)
        }
        words.addView(under)
        frame.addView(words)

        val parts = ArrayList<View?>()
        if (s == null) {
            Recorder.lastError?.let { parts += look.status(Icon.Kind.ALERT, Ink.AMBER, it) }
            val p = look.panel()
            p.addView(look.text("Six short questions, then talk about your day.", 16f, Ink.TEXT, look.bold))
            p.addView(look.text("Tap Next question as you go. Or pocket the phone and just keep talking: the app sorts your words into the right places afterwards. Somewhere quiet works best.", 14f, Ink.QUIET).apply { setPadding(0, look.dp(6), 0, 0) })
            p.addView(look.button("Start recording", main = true).apply { setOnClickListener { start() } }, look.wide(56, 14))
            parts += p
            parts += eveningRow()
            parts += look.button("Fill in by tapping instead", outlined = true).apply {
                setOnClickListener { act.replace(CheckScreen(act, null, date)) }
            }
        } else {
            val q = QUESTIONS[index]
            val last = index == QUESTIONS.size - 1
            val p = look.panel()
            p.addView(look.text(if (index < GUIDED) "Question ${index + 1}" else "Last part", 13f, Ink.QUIET))
            p.addView(look.title(q.ask, 24f).apply { setPadding(0, look.dp(2), 0, look.dp(8)) })
            when (q.key) {
                "top3done" -> store.top3(date).filter { it.isNotBlank() }.forEachIndexed { i, t ->
                    p.addView(look.text("${i + 1}. $t", 14f, Ink.QUIET))
                }
                "mood" -> p.addView(scale(MOOD_WORDS, ScaleView.MOOD, s.entries.mood?.plus(3)) { v -> s.entries.mood = v - 3 })
                "energy" -> p.addView(scale(ENERGIES, ScaleView.ENERGY, s.entries.energy?.minus(1)) { v -> s.entries.energy = v + 1 })
                "felt" -> p.addView(look.flow(store.feltOptions().map { o ->
                    look.chip(plainName(o), o in s.entries.felt) {
                        if (!s.entries.felt.remove(o)) s.entries.felt += o
                        synchronized(s) { store.saveSession(s) }
                        act.render()
                    }
                }))
            }
            if (q.key in setOf("mood", "energy", "felt")) {
                p.addView(look.text("Say it or tap it.", 13f, Ink.QUIET).apply { setPadding(0, look.dp(8), 0, 0) })
            }
            wave = WaveView(act).apply { live = !Recorder.paused }
            p.addView(wave, look.wide(40, 10))
            val buttons = look.row().apply { setPadding(0, look.dp(12), 0, 0) }
            buttons.addView(look.button(if (Recorder.paused) "Resume" else "Pause").apply {
                setOnClickListener { Recorder.paused = !Recorder.paused; act.render() }
            }, LinearLayout.LayoutParams(0, look.dp(56), 1f))
            buttons.addView(look.button(if (last) "Finish for the day" else "Next question", main = true).apply {
                setOnClickListener { if (last) finish() else { Recorder.mark(); act.render() } }
            }, LinearLayout.LayoutParams(0, look.dp(56), 1.4f).apply { leftMargin = look.dp(8) })
            p.addView(buttons)
            parts += p
            parts += look.text(
                if (Recorder.paused) "Paused. Nothing is being recorded."
                else "Pocket the phone and keep talking. The screen can go off. It is saved as it goes.",
                14f, Ink.QUIET,
            )
            parts += eveningRow()
            if (!last) parts += look.button("Finish for the day", outlined = true).apply { setOnClickListener { finish() } }
        }
        return page(*parts.toTypedArray(), top = frame)
    }

    private fun scale(words: List<String>, colors: IntArray, picked: Int?, set: (Int) -> Unit): View {
        val col = look.column()
        col.addView(look.text(picked?.let { words[it] } ?: "Not picked", 16f, if (picked == null) Ink.QUIET else Ink.TEXT, look.bold).apply { gravity = Gravity.CENTER }, look.wide())
        col.addView(ScaleView(act, colors) { v ->
            set(v)
            live?.let { s -> synchronized(s) { store.saveSession(s) } }
            act.render()
        }.apply { this.picked = picked ?: -1 }, look.wide(topDp = 4))
        val ends = look.row()
        ends.addView(look.text(words.first(), 13f, Ink.QUIET), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        ends.addView(look.text(words.last(), 13f, Ink.QUIET))
        col.addView(ends)
        return col
    }

    private fun eveningRow(): View {
        val due = store.habits().inGroup("Evening", date)
        val day = store.day(date)
        val p = look.panel()
        p.addView(look.linkRow("Evening habits", "${due.count { day.ticked(it) }} of ${due.size}") { act.open(GroupScreen(act, "Evening", date)) })
        return p
    }

    private fun start() {
        act.withMicrophone { ok ->
            if (!ok) {
                Recorder.lastError = "The microphone is not allowed yet. Allow it in the phone's settings for this app, or fill in by tapping."
                act.render()
            } else {
                val s = Session(UUID.randomUUID().toString(), date.toString(), "night")
                // Anything already tapped for this day carries over, so a tap is never lost.
                store.dayIfKnown(date)?.let { d -> s.entries.mood = d.mood; s.entries.energy = d.energy; s.entries.felt.addAll(d.felt) }
                sessionId = s.id
                Recorder.start(act, s)
            }
        }
    }

    private fun finish() {
        Recorder.stop(act)
    }

    private fun leave() {
        // Going back does not stop a recording. The notification and the Today screen lead back here.
        act.back()
    }

    override fun tick() {
        val s = live
        if (s != null) {
            timer?.text = Fmt.clock(s.clockMs)
            wave?.push(Recorder.level)
        }
        if (Recorder.changes != seenChanges) {
            seenChanges = Recorder.changes
            val id = sessionId
            if (Recorder.session == null && id != null && store.session(id)?.let { it.frames > 0 } == true) {
                act.replace(CheckScreen(act, id, date))     // the recording ended: on to checking it
            } else {
                sessionId = Recorder.session?.id ?: sessionId
                act.render()
            }
        }
    }
}

/** One group's tick boxes on their own, opened from the night walk. */
class GroupScreen(act: MainActivity, private val group: String, private val date: LocalDate) : Screen(act) {
    override fun build(): View {
        val day = store.day(date)
        val due = store.habits().inGroup(group, date)
        val p = look.panel()
        p.addView(look.heading("$group habits", "${due.count { day.ticked(it) }} of ${due.size}"))
        p.addView(look.grid(due.map { h ->
            look.tickTile(h.name, day.ticked(h)) {
                synchronized(store) { val d = store.day(date); d.setTick(h, !d.ticked(h)); store.saveDay(d) }
                Sync.kick()
                act.render()
            }
        }))
        return page(p, top = look.backHeader(Days.title(date)) { act.back() })
    }
}

/** Speak today's top three in the morning, when none were set the night before. */
class SayScreen(act: MainActivity, private val date: LocalDate) : Screen(act) {
    private var wave: WaveView? = null
    private var timer: TextView? = null
    private var seenChanges = Recorder.changes
    private var sessionId: String? = Recorder.session?.takeIf { it.kind == "top3" }?.id

    override fun build(): View {
        wave = null; timer = null
        val s = Recorder.session?.takeIf { it.kind == "top3" }
        val saved = sessionId?.let { store.session(it) }
        val p = look.panel()
        when {
            s != null -> {
                p.addView(look.status(Icon.Kind.DOT, Ink.AMBER, "Listening"))
                timer = look.text(Fmt.clock(s.clockMs), 44f, Ink.TEXT, look.bold)
                p.addView(timer)
                wave = WaveView(act)
                p.addView(wave, look.wide(40, 6))
                p.addView(look.text("Name up to three things for today, then tap Done.", 14f, Ink.QUIET).apply { setPadding(0, look.dp(10), 0, 0) })
                p.addView(look.button("Done", main = true).apply { setOnClickListener { Recorder.stop(act) } }, look.wide(56, 14))
            }
            saved != null && saved.state == "RECORDED" -> {
                p.addView(look.status(Icon.Kind.WAIT, Ink.AMBER, if (Sync.offline) "Waiting for signal" else "Turning it into text"))
                p.addView(look.text(
                    if (Sync.offline) "No signal. It is safe on this phone, and your top three will fill in when signal is back."
                    else "This takes a few seconds.", 14f, Ink.QUIET,
                ).apply { setPadding(0, look.dp(6), 0, 0) })
                p.addView(look.button("Back to today").apply { setOnClickListener { act.back() } }, look.wide(48, 14))
            }
            saved != null -> {
                val items = store.top3(date).filter { it.isNotBlank() }
                if (items.isEmpty()) {
                    p.addView(look.status(Icon.Kind.ALERT, Ink.AMBER, "Nothing was heard"))
                    p.addView(look.text(saved.problem ?: "Try again somewhere quieter, or type them.", 14f, Ink.QUIET).apply { setPadding(0, look.dp(6), 0, 0) })
                } else {
                    p.addView(look.status(Icon.Kind.TICK, Ink.BLUE, "Top 3 set"))
                    items.forEachIndexed { i, t -> p.addView(look.text("${i + 1}. $t", 16f).apply { setPadding(0, look.dp(8), 0, 0) }) }
                }
                p.addView(look.button("Back to today", main = true).apply { setOnClickListener { act.back() } }, look.wide(56, 14))
            }
            else -> {
                Recorder.lastError?.let { p.addView(look.status(Icon.Kind.ALERT, Ink.AMBER, it)); p.addView(look.gap(8)) }
                p.addView(look.text("What are your top three for today?", 16f, Ink.TEXT, look.bold))
                p.addView(look.text("Tap Start, say them, then tap Done.", 14f, Ink.QUIET).apply { setPadding(0, look.dp(6), 0, 0) })
                p.addView(look.button("Start", main = true).apply { setOnClickListener { start() } }, look.wide(56, 14))
            }
        }
        return page(p, top = look.backHeader("Today's top 3") { act.back() })
    }

    private fun start() {
        act.withMicrophone { ok ->
            if (!ok) {
                Recorder.lastError = "The microphone is not allowed yet."
                act.render()
            } else {
                val s = Session(UUID.randomUUID().toString(), date.toString(), "top3")
                sessionId = s.id
                Recorder.start(act, s)
            }
        }
    }

    override fun tick() {
        Recorder.session?.let { s -> timer?.text = Fmt.clock(s.clockMs); wave?.push(Recorder.level) }
        if (Recorder.changes != seenChanges) {
            seenChanges = Recorder.changes
            act.render()
        }
    }
}

/**
 * Check what was heard, fix anything with a tap, then save the day. Nothing from the
 * recording reaches Notion until Save is tapped here. With no recording it is the same
 * form, filled in by taps.
 */
class CheckScreen(act: MainActivity, private val sessionId: String?, private val date: LocalDate) : Screen(act) {

    private var entries: NightEntries? = null
    private var showWords = false

    override fun build(): View {
        val s = sessionId?.let { store.session(it) }
        val head = look.backHeader(if (s == null) "Night journal" else "Check your journal") { act.back() }

        if (s != null && s.state == "RECORDED") {
            entries = null
            val p = look.panel()
            p.addView(verdictLine(look, s))
            val total = s.pieces?.size ?: 0
            p.addView(look.gap(10))
            if (Sync.offline) {
                p.addView(look.status(Icon.Kind.WAIT, Ink.AMBER, "Waiting for signal"))
                p.addView(look.text("Your recording is safe on this phone. It will be turned into text when signal is back, and will then wait here for you to check. You can close the app.", 14f, Ink.QUIET).apply { setPadding(0, look.dp(6), 0, 0) })
            } else {
                p.addView(look.status(Icon.Kind.WAIT, Ink.AMBER, "Turning your words into text"))
                p.addView(look.text(
                    (if (total > 0) "${s.piecesDone} of $total pieces done. " else "") + "About a minute for every ten minutes of talking. You can close the app: it will be ready to check when you come back.",
                    14f, Ink.QUIET,
                ).apply { setPadding(0, look.dp(6), 0, 0) })
                Sync.lastError?.let { p.addView(look.text("Last try did not work: $it", 13f, Ink.AMBER).apply { setPadding(0, look.dp(6), 0, 0) }) }
            }
            return page(p, top = head)
        }

        val e = entries ?: (if (s != null && s.state == "READY") s.entries.also { fillBlanksFromDay(it) } else NightEntries().also { it.takeDay(store.day(date)) })
        entries = e
        val keep: () -> Unit = {
            if (s != null && s.state == "READY") synchronized(s) { s.entries = e; store.saveSession(s) }
            act.render()
        }

        val parts = ArrayList<View?>()
        if (s != null) {
            val p = look.panel()
            p.addView(verdictLine(look, s))
            s.problem?.let { p.addView(look.text(it, 14f, Ink.AMBER).apply { setPadding(0, look.dp(6), 0, 0) }) }
            p.addView(look.text("This is what was heard. Tap anything to fix it. Nothing is saved until you tap Save the day.", 14f, Ink.QUIET).apply { setPadding(0, look.dp(6), 0, 0) })
            parts += p
        }

        parts += textList("Three good things", e.gratitudes, "Good thing", keep)

        val top3 = store.top3(date)
        val donePanel = look.panel()
        donePanel.addView(look.heading("Today's top 3 done?", null))
        if (top3.all { it.isBlank() }) {
            donePanel.addView(look.text("No top three was set for this day.", 14f, Ink.QUIET))
        } else {
            var first = true
            for (i in 0..2) {
                if (top3[i].isBlank()) continue
                if (!first) donePanel.addView(look.gap(8))
                first = false
                donePanel.addView(look.tickTile(top3[i], e.done[i] == true) { e.done[i] = e.done[i] != true; keep() }, look.wide())
            }
        }
        parts += donePanel

        parts += textList("Tomorrow's top 3", e.tomorrow, "Priority", keep)

        val mood = look.panel()
        mood.addView(look.heading("Mood", null))
        mood.addView(scale(MOOD_WORDS, ScaleView.MOOD, e.mood?.plus(3)) { v -> e.mood = if (e.mood == v - 3) null else v - 3; keep() })
        parts += mood

        val energy = look.panel()
        energy.addView(look.heading("Energy", null))
        energy.addView(scale(ENERGIES, ScaleView.ENERGY, e.energy?.minus(1)) { v -> e.energy = if (e.energy == v + 1) null else v + 1; keep() })
        parts += energy

        val felt = look.panel()
        felt.addView(look.heading("What showed up", if (e.felt.isEmpty()) "nothing picked" else "${e.felt.size} picked"))
        felt.addView(look.flow(store.feltOptions().map { o ->
            look.chip(plainName(o), o in e.felt) { if (!e.felt.remove(o)) e.felt += o; keep() }
        }))
        parts += felt

        val talk = look.panel()
        talk.addView(look.heading("About the day", null))
        val shown = if (e.talk.length > 320) e.talk.take(320).trimEnd() + "…" else e.talk
        talk.addView(look.text(shown.ifBlank { "Nothing yet. Tap to add." }, 15f, if (e.talk.isBlank()) Ink.QUIET else Ink.TEXT).apply {
            minHeight = look.dp(44)
            isClickable = true
            setOnClickListener {
                act.open(EditTextScreen(act, "About the day", "", e.talk, lines = 10) { t -> e.talk = t; keep() })
            }
        })
        if (s != null && s.transcript().isNotBlank()) {
            talk.addView(look.text("Everything you said also goes into the day's page in Notion, in full.", 13f, Ink.QUIET).apply { setPadding(0, look.dp(8), 0, 0) })
            talk.addView(look.linkRow(if (showWords) "Hide the full words" else "Show the full words") { showWords = !showWords; act.render() })
            if (showWords) talk.addView(look.text(s.transcript(), 14f, Ink.QUIET))
        }
        parts += talk

        parts += look.button("Save the day", main = true).apply { setOnClickListener { save(s, e) } }
        return page(*parts.toTypedArray(), top = head)
    }

    /** A second recording for the same day adds to what is already there, never wipes it. */
    private fun fillBlanksFromDay(e: NightEntries) {
        val day = store.dayIfKnown(date) ?: return
        for (i in 0..2) {
            if (e.gratitudes[i].isBlank()) e.gratitudes[i] = day.text["Grateful ${i + 1}"] ?: ""
            if (e.tomorrow[i].isBlank()) e.tomorrow[i] = day.text["Tomorrow #${i + 1}"] ?: ""
            if (e.done[i] == null && day.done[i]) e.done[i] = true
        }
        if (e.mood == null) e.mood = day.mood
        if (e.energy == null) e.energy = day.energy
        if (e.felt.isEmpty()) e.felt.addAll(day.felt)
        val had = day.text["Today"] ?: ""
        if (had.isNotBlank() && !e.talk.contains(had)) e.talk = if (e.talk.isBlank()) had else had + "\n\n" + e.talk
    }

    private fun textList(title: String, items: Array<String>, word: String, keep: () -> Unit): View {
        val p = look.panel()
        p.addView(look.heading(title, "${items.count { it.isNotBlank() }} of 3"))
        for (i in 0..2) {
            val r = look.row().apply {
                minimumHeight = look.dp(48)
                isClickable = true
                setOnClickListener {
                    act.open(EditTextScreen(act, "$word ${i + 1}", "", items[i], lines = 2) { t -> items[i] = t; keep() })
                }
            }
            r.addView(look.text("${i + 1}", 15f, Ink.QUIET, look.bold), LinearLayout.LayoutParams(look.dp(22), WRAP_CONTENT))
            r.addView(look.text(items[i].ifBlank { "Tap to add" }, 15f, if (items[i].isBlank()) Ink.QUIET else Ink.TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            p.addView(r)
        }
        return p
    }

    private fun scale(words: List<String>, colors: IntArray, picked: Int?, pick: (Int) -> Unit): View {
        val col = look.column()
        col.addView(look.text(picked?.let { words[it] } ?: "Not picked", 16f, if (picked == null) Ink.QUIET else Ink.TEXT, look.bold).apply { gravity = Gravity.CENTER }, look.wide())
        col.addView(ScaleView(act, colors, pick).apply { this.picked = picked ?: -1 }, look.wide(topDp = 4))
        val ends = look.row()
        ends.addView(look.text(words.first(), 13f, Ink.QUIET), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        ends.addView(look.text(words.last(), 13f, Ink.QUIET))
        col.addView(ends)
        return col
    }

    private fun save(s: Session?, e: NightEntries) {
        synchronized(store) {
            val day = store.day(date)
            e.saveTo(day)
            store.saveDay(day)
            if (s != null && s.state == "READY") {
                s.entries = e
                s.state = "SAVED"
                s.savedAtMs = System.currentTimeMillis()
                store.saveSession(s)
            }
        }
        Nudge.clear(act)
        Sync.kick(0)
        act.replace(DoneScreen(act, date))
    }
}

/** The end of the day: what was kept, whether it is saved, and one tap for bedtime. */
class DoneScreen(act: MainActivity, private val date: LocalDate) : Screen(act) {
    override fun build(): View {
        val day = store.day(date)
        val due = store.habits().filter { it.activeOn(date) }
        val kept = due.count { day.ticked(it) }

        val frame = FrameLayout(act)
        frame.addView(SceneView(act).apply { night = true; lanterns = GUIDED; lit = journalQuestionsDone(day) }, FrameLayout.LayoutParams(MATCH_PARENT, look.dp(240)))
        val words = look.column().apply { setPadding(look.dp(16), look.dp(18), look.dp(16), 0) }
        words.addView(look.title("Done for\nthe day"))
        words.addView(look.text(Days.longTitle(date), 14f, Ink.TEXT).apply { setPadding(0, look.dp(6), 0, 0) })
        frame.addView(words)

        val stats = look.panel()
        val r = look.row()
        for ((big, small) in listOf("$kept of ${due.size}" to "habits kept", "${day.gratitudeCount} of 3" to "good things", "${day.done.count { it }} of 3" to "top 3 done")) {
            val c = look.column()
            c.addView(look.text(big, 18f, Ink.TEXT, look.bold))
            c.addView(look.text(small, 13f, Ink.QUIET))
            r.addView(c, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        stats.addView(r)

        val saved = look.panel()
        val waiting = store.waiting()
        saved.addView(
            when {
                waiting == 0 -> look.status(Icon.Kind.TICK, Ink.BLUE, "Saved to Notion")
                Sync.offline -> look.status(Icon.Kind.WAIT, Ink.AMBER, "No signal. Saved on this phone, and it will go to Notion when signal is back.")
                else -> look.status(Icon.Kind.WAIT, Ink.QUIET, "Saving to Notion")
            },
        )
        val lit = journalQuestionsDone(day)
        val lanternWords = if (lit >= GUIDED) "All six lanterns are lit. Put the phone on charge. See you in the morning."
        else "$lit of $GUIDED lanterns lit. The rest can be filled in later from Today or Catch up."
        saved.addView(look.text(lanternWords, 14f, Ink.QUIET).apply { setPadding(0, look.dp(8), 0, 0) })

        val bed = look.panel()
        val at = clockOf(day.bedtime)
        val row = look.row()
        if (at == null) {
            row.addView(look.text("Heading to bed now?", 15f, Ink.QUIET), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(look.button("Going to bed").apply {
                setOnClickListener {
                    synchronized(store) { val d = store.day(date); d.setBed(nowIso()); store.saveDay(d) }
                    Sync.kick()
                    act.render()
                }
            })
        } else {
            row.addView(look.status(Icon.Kind.TICK, Ink.BLUE, "Bed at $at", 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        bed.addView(row)

        return page(stats, saved, bed, look.button("Close", main = true).apply { setOnClickListener { act.home() } }, top = frame)
    }
}
