package app.onepeace

import android.app.TimePickerDialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

fun nowIso(): String = OffsetDateTime.now().withSecond(0).withNano(0).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

/** "6:35 am" from a saved time such as 2026-12-30T06:35:00+11:00. */
fun clockOf(iso: String?): String? = try {
    val t = OffsetDateTime.parse(iso)
    Days.clock(t.hour, t.minute)
} catch (e: Exception) {
    null
}

/**
 * The Today screen: the morning check-in, the day's ticks and the way in to the night
 * close-out. The same screen, given a date, is what a past day opens as from Catch up.
 */
class TodayScreen(act: MainActivity, private val fixed: LocalDate? = null) : Screen(act) {

    override val showBar: Boolean get() = fixed == null
    private val date: LocalDate get() = fixed ?: store.today()

    private fun change(block: (DayData) -> Unit) {
        synchronized(store) {
            val day = store.day(date)
            block(day)
            store.saveDay(day)
        }
        Sync.kick()
        act.render()
    }

    override fun build(): View {
        val day = store.day(date)
        val habits = store.habits()
        val hour = LocalDateTime.now().hour
        val part = when {
            fixed != null -> "past"
            hour >= 17 || hour < store.dayEndHour -> "night"
            hour < 12 -> "morning"
            else -> "day"
        }

        val parts = ArrayList<View?>()
        if (store.practice) parts += look.status(Icon.Kind.DOT, Ink.AMBER, "Practice mode: saves go to the practice copy", 13f)
        parts += recordingCards()
        if (habits.isEmpty()) parts += emptyHabits()

        val morning = groupPanel("Morning habits", "Morning", day, habits)
        val top3 = top3Panel(day)
        val training = groupPanel("Training", "Training", day, habits)
        val detox = groupPanel("Detox held", "Detox", day, habits)
        val rituals = groupPanel("Rituals", "Rituals", day, habits)
        val evening = groupPanel("Evening habits", "Evening", day, habits)
        val night = nightPanel(day)
        val wake = if (part == "morning" || part == "past" || day.wokeUp != null) wakeRow(day) else null

        when (part) {
            "morning" -> parts += listOf(wake, morning, top3, training, detox, rituals, evening, night)
            "day" -> parts += listOf(top3, training, detox, rituals, morning, wake, evening, night)
            "night" -> parts += listOf(night, evening, top3, training, detox, rituals, morning, wake)
            else -> parts += listOf(wake, morning, top3, training, detox, rituals, evening, night)
        }

        if (fixed == null) {
            val more = look.panel()
            more.addView(look.linkRow("Catch up on past days", catchUpCount()) { act.open(CatchUpScreen(act)) })
            more.addView(look.linkRow("Change habits") { act.open(HabitsScreen(act)) })
            more.addView(look.linkRow("Settings") { act.open(SettingsScreen(act)) })
            parts += more
        }
        parts += savingLine()

        val top: View = if (fixed != null) {
            look.backHeader(Days.title(date)) { act.back() }
        } else {
            scene(part, day, habits)
        }
        return page(*parts.toTypedArray(), top = top)
    }

    private fun scene(part: String, day: DayData, habits: List<Habit>): View {
        val frame = FrameLayout(act)
        val scene = SceneView(act)
        val title: String
        val count: String
        if (part == "night") {
            val lit = questionsDone(day)
            scene.night = true; scene.lanterns = GUIDED; scene.lit = lit
            title = "Evening"
            count = if (day.journalDone) "Night journal done" else "$lit of $GUIDED journal questions done"
        } else {
            val due = habits.inGroup("Morning", date)
            val done = due.count { day.ticked(it) }
            scene.lanterns = due.size; scene.lit = done
            title = if (part == "morning") "Morning" else "Today"
            count = if (due.isEmpty()) "" else "$done of ${due.size} morning habits"
        }
        frame.addView(scene, FrameLayout.LayoutParams(MATCH_PARENT, look.dp(192)))
        val words = look.column().apply { setPadding(look.dp(16), look.dp(14), look.dp(16), 0) }
        words.addView(look.title(title))
        words.addView(look.text(Days.longTitle(date), 14f, Ink.TEXT))
        if (count.isNotEmpty()) words.addView(look.text(count, 14f, Ink.TEXT, look.bold).apply { setPadding(0, look.dp(2), 0, 0) })
        frame.addView(words)
        return frame
    }

    /** How many of the six journal questions have an answer saved for this day. */
    private fun questionsDone(day: DayData): Int = journalQuestionsDone(day)

    private fun recordingCards(): List<View> {
        val out = ArrayList<View>()
        for (s in store.sessions()) {
            if (s.id == Recorder.session?.id) continue
            val what = if (s.kind == "night") "journal" else "top 3"
            val forDay = Days.title(LocalDate.parse(s.date))
            when (s.state) {
                "RECORDED" -> {
                    val p = look.panel()
                    val total = s.pieces?.size ?: 0
                    val words = when {
                        Sync.offline -> "No signal. Your $what recording for $forDay is safe on this phone. It will be turned into text when signal is back."
                        total > 0 -> "Turning your $what for $forDay into text: ${s.piecesDone} of $total pieces."
                        else -> "Turning your $what for $forDay into text."
                    }
                    p.addView(look.status(Icon.Kind.WAIT, Ink.AMBER, if (Sync.offline) "Waiting for signal" else "Working on it"))
                    p.addView(look.text(words, 14f, Ink.QUIET).apply { setPadding(0, look.dp(6), 0, 0) })
                    out += p
                }
                "READY" -> if (s.kind == "night") {
                    val p = look.panel()
                    p.addView(look.linkRow("Your journal for $forDay is ready to check", color = Ink.AMBER) {
                        act.open(CheckScreen(act, s.id, LocalDate.parse(s.date)))
                    })
                    out += p
                }
            }
        }
        return out
    }

    private fun emptyHabits(): View {
        val p = look.panel()
        val words = when {
            !App.api.hasKey -> "This build has no access key, so it cannot reach Notion. Install the build from the Releases page."
            Sync.lastError != null -> "The habit list could not be loaded: ${Sync.lastError}"
            Sync.offline -> "No signal yet. Your habits will appear once the phone has been online."
            else -> "Getting your habits from Notion."
        }
        p.addView(look.status(if (Sync.lastError != null) Icon.Kind.ALERT else Icon.Kind.WAIT, Ink.AMBER, "No habits here yet"))
        p.addView(look.text(words, 14f, Ink.QUIET).apply { setPadding(0, look.dp(6), 0, 0) })
        return p
    }

    private fun wakeRow(day: DayData): View {
        val p = look.panel()
        val up = clockOf(day.wokeUp)
        val r = look.row()
        if (up == null) {
            r.addView(look.text("When did you get up?", 15f, Ink.QUIET), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (fixed == null) {
                r.addView(look.button("I'm up").apply { setOnClickListener { setWoke(nowIso()) } })
            } else {
                r.addView(look.button("Set time").apply { setOnClickListener { pickWake(day) } })
            }
        } else {
            r.addView(look.status(Icon.Kind.TICK, Ink.BLUE, "Up at $up", 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            r.addView(look.text("Change", 14f, Ink.LINK).apply {
                gravity = Gravity.CENTER
                minHeight = look.dp(44)
                setPadding(look.dp(12), 0, 0, 0)
                isClickable = true
                setOnClickListener { pickWake(day) }
            })
        }
        p.addView(r)
        return p
    }

    private fun pickWake(day: DayData) {
        val start = try { OffsetDateTime.parse(day.wokeUp) } catch (e: Exception) { OffsetDateTime.now() }
        TimePickerDialog(act, { _, h, m ->
            val at = OffsetDateTime.of(date.atTime(h, m), OffsetDateTime.now().offset)
            setWoke(at.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
        }, start.hour, start.minute, false).show()
    }

    private fun setWoke(iso: String) = change { day ->
        day.setWoke(iso)
        // Sleep is last night's bedtime to this morning's wake-up.
        val bed = store.dayIfKnown(date.minusDays(1))?.bedtime
        sleepHours(bed, iso)?.let { day.setSleep(it) }
    }

    private fun groupPanel(title: String, group: String, day: DayData, habits: List<Habit>): View? {
        val due = habits.inGroup(group, date)
        if (due.isEmpty()) return null
        val p = look.panel()
        val done = due.count { day.ticked(it) }
        p.addView(look.heading(title, "$done of ${due.size}"))
        val solo = due.filter { it.solo }
        for (h in solo) {
            p.addView(look.tickTile(h.name, day.ticked(h)) { change { d -> d.setTick(h, !d.ticked(h)) } }, look.wide())
            p.addView(look.gap(8))
        }
        p.addView(look.grid(due.filter { !it.solo }.map { h ->
            look.tickTile(h.name, day.ticked(h)) { change { d -> d.setTick(h, !d.ticked(h)) } }
        }))
        return p
    }

    private fun top3Panel(day: DayData): View {
        val p = look.panel()
        val items = store.top3(date)
        val set = items.count { it.isNotBlank() }
        if (set == 0) {
            p.addView(look.heading("Today's top 3", "not set"))
            p.addView(look.text("No top three was set last night. Say them now, or leave it.", 14f, Ink.QUIET))
            val r = look.row().apply { setPadding(0, look.dp(10), 0, 0) }
            r.addView(look.button("Say your top 3").apply { setOnClickListener { act.open(SayScreen(act, date)) } }, LinearLayout.LayoutParams(0, look.dp(48), 1f))
            r.addView(look.button("Type them").apply { setOnClickListener { typeTop3() } }, LinearLayout.LayoutParams(0, look.dp(48), 1f).apply { leftMargin = look.dp(8) })
            p.addView(r)
            return p
        }
        val done = (0..2).count { items[it].isNotBlank() && day.done[it] }
        p.addView(look.heading("Today's top 3", "$done of $set"))
        var first = true
        for (i in 0..2) {
            if (items[i].isBlank()) continue
            if (!first) p.addView(look.gap(8))
            first = false
            p.addView(look.tickTile(items[i], day.done[i]) { change { d -> d.setDone(i, !d.done[i]) } }, look.wide())
        }
        return p
    }

    private fun typeTop3() {
        act.open(EditTextScreen(act, "Today's top 3", "One on each line, up to three.", "", lines = 3) { text ->
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(3)
            synchronized(store) {
                val before = store.day(date.minusDays(1))
                lines.forEachIndexed { i, s -> before.setText("Tomorrow #${i + 1}", s) }
                store.saveDay(before)
            }
            Sync.kick()
        })
    }

    private fun nightPanel(day: DayData): View {
        val p = look.panel()
        if (day.journalDone) {
            p.addView(look.heading("Night journal", null))
            p.addView(look.status(Icon.Kind.TICK, Ink.BLUE, "Done for ${Days.title(date)}"))
            p.addView(look.linkRow("Look at it or change it") { act.open(CheckScreen(act, null, date)) })
        } else {
            p.addView(look.heading("Night journal", "${questionsDone(day)} of $GUIDED"))
            p.addView(look.text("Six short questions, then talk about the day. Walk and talk with the phone in your pocket.", 14f, Ink.QUIET))
            // The one violet button of this screen.
            p.addView(look.button("Start the night walk", main = true).apply {
                setOnClickListener { act.open(NightScreen(act, date)) }
            }, look.wide(56, 12))
        }
        return p
    }

    private fun catchUpCount(): String? {
        val habits = store.habits()
        if (habits.isEmpty()) return null
        val today = store.today()
        val n = (1..7).count { !statusOf(store.dayIfKnown(today.minusDays(it.toLong())), habits, today.minusDays(it.toLong())).allDone }
        return if (n == 0) "all done" else "$n to fill in"
    }

    private fun savingLine(): View {
        val waiting = store.waiting()
        return when {
            Sync.lastError != null -> look.status(Icon.Kind.ALERT, Ink.AMBER, "Not saved yet: ${Sync.lastError}", 13f)
            waiting == 0 && store.getLong("lastSyncMs") > 0 -> look.status(Icon.Kind.TICK, Ink.BLUE, "Saved to Notion", 13f)
            Sync.offline -> look.status(Icon.Kind.WAIT, Ink.AMBER, "No signal. $waiting waiting to send. Safe on this phone.", 13f)
            waiting > 0 -> look.status(Icon.Kind.WAIT, Ink.QUIET, "Saving to Notion", 13f)
            else -> look.status(Icon.Kind.WAIT, Ink.QUIET, "Not connected to Notion yet", 13f)
        }
    }
}

/** Past days, newest first. Tapping one opens it as the Today screen for that date. */
class CatchUpScreen(act: MainActivity) : Screen(act) {
    private var shown = 14

    override fun build(): View {
        val habits = store.habits()
        val today = store.today()
        val list = look.panel()
        for (i in 1..shown) {
            val date = today.minusDays(i.toLong())
            val st = statusOf(store.dayIfKnown(date), habits, date)
            val r = look.row().apply {
                minimumHeight = look.dp(56)
                isClickable = true
                setOnClickListener { act.open(TodayScreen(act, date)) }
            }
            val words = look.column()
            words.addView(look.text(Days.title(date), 15f, Ink.TEXT, look.bold))
            words.addView(look.text(st.words, 13f, Ink.QUIET))
            r.addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (st.allDone) {
                r.addView(look.status(Icon.Kind.TICK, Ink.BLUE, "Done"))
            } else {
                r.addView(look.text("Fill in", 14f, Ink.AMBER, look.bold).apply { setPadding(0, 0, look.dp(6), 0) })
                r.addView(look.icon(Icon.Kind.CHEVRON, Ink.AMBER, 16))
            }
            list.addView(r)
        }
        val older = look.panel().apply {
            addView(look.linkRow("Older days") { shown += 14; act.render() })
        }
        return page(
            look.text("Pick a day. It opens the same screen as today.", 14f, Ink.QUIET),
            list,
            look.text("Filling in a day later counts the same as doing it on the day.", 14f, Ink.QUIET),
            older,
            top = look.backHeader("Catch up") { act.back() },
        )
    }
}

/** A place in the bottom menu that a later stage of the build fills in. */
class SoonScreen(act: MainActivity, private val name: String) : Screen(act) {
    override val showBar = true

    override fun build(): View {
        val words = when (name) {
            "Quests" -> "Your tasks will live here: speak one, sort it with two taps."
            "Talk" -> "This button will take a spoken task from anywhere in the app."
            "Focus" -> "The focus timer will live here: pomodoro, stopwatch and log it after."
            else -> "Bounty, levels, streaks and trends will live here."
        }
        val p = look.panel()
        p.addView(look.status(Icon.Kind.WAIT, Ink.QUIET, "Not built yet"))
        p.addView(look.text(words, 15f, Ink.TEXT).apply { setPadding(0, look.dp(8), 0, 0) })
        p.addView(look.text("This build covers habits and the night journal. This part comes in a later stage.", 14f, Ink.QUIET).apply {
            setPadding(0, look.dp(8), 0, 0)
        })
        val head = look.title(name).apply { setPadding(look.dp(16), look.dp(14), look.dp(16), look.dp(4)) }
        return page(p, top = head)
    }
}

/** How many of the six journal questions have an answer saved for this day. */
fun journalQuestionsDone(day: DayData): Int {
    var n = 0
    if (day.gratitudeCount > 0) n++
    if (day.closeout || day.done.any { it }) n++
    if ((1..3).any { !day.text["Tomorrow #$it"].isNullOrBlank() }) n++
    if (day.mood != null) n++
    if (day.energy != null) n++
    if (day.closeout || day.felt.isNotEmpty()) n++
    return n
}
