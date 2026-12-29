package app.onepeace

import android.Manifest
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONObject
import java.time.LocalDate

/** Type or say a short piece of text. Used for a fix, a habit's name and the like. */
class EditTextScreen(
    act: MainActivity,
    private val title: String,
    private val hint: String,
    private val initial: String,
    private val lines: Int = 1,
    private val onSave: (String) -> Unit,
) : Screen(act) {

    override val redrawOnSync = false
    private var box: EditText? = null
    private var typed: String? = null

    override fun build(): View {
        val edit = EditText(act).apply {
            setText(typed ?: initial)
            setSelection(text.length)
            setTextColor(Ink.TEXT)
            setHintTextColor(Ink.QUIET)
            textSize = 16f
            typeface = look.regular
            background = look.fill(Ink.UNTICKED, 12)
            setPadding(look.dp(12), look.dp(12), look.dp(12), look.dp(12))
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                (if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
            minLines = lines
            if (lines == 1) maxLines = 1
        }
        box = edit
        val p = look.panel()
        if (hint.isNotEmpty()) p.addView(look.text(hint, 14f, Ink.QUIET).apply { setPadding(0, 0, 0, look.dp(8)) })
        p.addView(edit, look.wide())
        val r = look.row().apply { setPadding(0, look.dp(12), 0, 0) }
        val say = look.row().apply {
            gravity = Gravity.CENTER
            background = look.fill(Ink.RAISED, 14)
            contentDescription = "Say it"
            addView(look.icon(Icon.Kind.MIC, Ink.TEXT, 20))
            addView(look.text("Say it", 16f, Ink.TEXT, look.bold).apply { setPadding(look.dp(8), 0, 0, 0) })
            isClickable = true
            setOnClickListener {
                typed = edit.text.toString()
                val ok = act.speak(title) { words ->
                    val had = typed.orEmpty().trim()
                    typed = if (lines > 1 && had.isNotEmpty()) had + "\n" + words else words
                    act.render()
                }
                if (!ok) {
                    typed = edit.text.toString()
                    AlertDialog.Builder(act).setMessage("This phone has no speak-to-type box. The microphone key on the keyboard does the same job.").setPositiveButton("OK", null).show()
                }
            }
        }
        r.addView(say, LinearLayout.LayoutParams(0, look.dp(56), 1f))
        r.addView(look.button("Save", main = true).apply {
            setOnClickListener {
                hideKeyboard()
                onSave(edit.text.toString().trim())
                act.back()
            }
        }, LinearLayout.LayoutParams(0, look.dp(56), 1.4f).apply { leftMargin = look.dp(8) })
        p.addView(r)
        return page(p, top = look.backHeader(title) { hideKeyboard(); act.back() })
    }

    private fun hideKeyboard() {
        val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        box?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    override fun onLeave() = hideKeyboard()
}

/**
 * Change habits. Every change is saved on the phone straight away and sent to Notion in
 * order. Nothing here can remove a tick box or an old tick: retiring a habit only hides it.
 */
class HabitsScreen(act: MainActivity) : Screen(act) {
    private var group = "Morning"

    override fun build(): View {
        val habits = store.habits()
        val tabs = look.flow(GROUPS.map { g -> look.chip(g, g == group) { group = g; act.render() } })

        val active = habits.filter { it.group == group && it.retiredOn == null }.sortedBy { it.order }
        val list = look.panel()
        list.addView(look.heading(group, if (active.size == 1) "1 habit" else "${active.size} habits"))
        if (active.isEmpty()) list.addView(look.text("No habits in this group.", 14f, Ink.QUIET))
        for (h in active) {
            val note = if (h.days.isEmpty()) null else h.days.joinToString(", ")
            list.addView(look.linkRow(h.name, note) { act.open(HabitEditScreen(act, h.id)) })
        }

        val add = look.row().apply {
            gravity = Gravity.CENTER
            background = look.fill(Ink.VIOLET, 14)
            contentDescription = "Add a habit"
            addView(look.icon(Icon.Kind.PLUS, Ink.GROUND, 18))
            addView(look.text("Add a habit", 16f, Ink.GROUND, look.bold).apply { setPadding(look.dp(8), 0, 0, 0) })
            isClickable = true
            setOnClickListener {
                act.open(EditTextScreen(act, "New habit", "Its name. It joins the $group group.", "") { name -> addHabit(name) })
            }
        }
        add.layoutParams = look.wide(56, 12)

        val retired = habits.filter { it.retiredOn != null }.sortedBy { it.order }
        val old = if (retired.isEmpty()) null else look.panel().apply {
            addView(look.heading("Retired", "${retired.size}"))
            for (h in retired) {
                val r = look.row().apply { minimumHeight = look.dp(48) }
                r.addView(look.text(h.name, 15f, Ink.QUIET), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                r.addView(look.text("Bring back", 14f, Ink.LINK).apply {
                    gravity = Gravity.CENTER
                    minHeight = look.dp(44)
                    isClickable = true
                    setOnClickListener { update(h, JSONObject().put("retiredOn", JSONObject.NULL)) { it.retiredOn = null } }
                })
                addView(r)
            }
        }

        val problem = store.getString("habitProblem")?.let { look.status(Icon.Kind.ALERT, Ink.AMBER, it, 13f) }
        return page(
            tabs, problem, list, add, old,
            look.text("Tap a habit to rename, move or retire it. Old ticks stay in Notion.", 14f, Ink.QUIET),
            top = look.backHeader("Habits") { act.back() },
        )
    }

    private fun addHabit(name: String) {
        val clean = plainName(name).take(80)
        if (clean.isEmpty()) return
        synchronized(store) {
            val habits = store.habits() as MutableList<Habit>
            if (habits.any { it.name.equals(clean, ignoreCase = true) && it.retiredOn == null }) return
            val h = Habit(
                id = store.newHabitId(), name = clean, group = group,
                order = (habits.maxOfOrNull { it.order } ?: 0.0) + 1, bounty = 1.0,
                activeFrom = store.today().toString(),
            )
            habits += h
            store.saveHabits()
            store.put("habitProblem", null)
            store.addHabitOp(HabitOp("add", h.id, JSONObject().put("name", h.name).put("group", h.group).put("order", h.order)
                .put("bounty", h.bounty).put("days", org.json.JSONArray(h.days)).put("activeFrom", h.activeFrom)))
        }
        Sync.kick()
    }

    private fun update(h: Habit, body: JSONObject, apply: (Habit) -> Unit) {
        synchronized(store) {
            apply(h)
            store.saveHabits()
            store.addHabitOp(HabitOp("update", h.id, body))
        }
        Sync.kick()
        act.render()
    }
}

class HabitEditScreen(act: MainActivity, private val habitId: String) : Screen(act) {

    private fun update(h: Habit, body: JSONObject, apply: (Habit) -> Unit) {
        synchronized(store) {
            apply(h)
            store.saveHabits()
            store.addHabitOp(HabitOp("update", h.id, body))
        }
        Sync.kick()
        act.render()
    }

    override fun build(): View {
        val h = store.habits().firstOrNull { it.id == habitId }
            ?: return page(look.text("This habit is no longer in the list.", 15f, Ink.QUIET), top = look.backHeader("Habit") { act.back() })

        val name = look.panel()
        name.addView(look.linkRow("Name", h.name) {
            act.open(EditTextScreen(act, "Rename habit", "Old ticks stay with it.", h.name) { n ->
                val clean = plainName(n).take(80)
                if (clean.isNotEmpty() && clean != h.name) {
                    synchronized(store) {
                        h.name = clean
                        store.saveHabits()
                        store.addHabitOp(HabitOp("rename", h.id, JSONObject().put("name", clean)))
                    }
                    Sync.kick()
                }
            })
        })

        val group = look.panel()
        group.addView(look.heading("Group", null))
        group.addView(look.flow(GROUPS.map { g ->
            look.chip(g, g == h.group) { if (g != h.group) update(h, JSONObject().put("group", g)) { it.group = g } }
        }))

        val days = look.panel()
        days.addView(look.heading("Which days", if (h.days.isEmpty()) "every day" else "${h.days.size} a week"))
        val week = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val chips = ArrayList<View>()
        chips += look.chip("Every day", h.days.isEmpty()) {
            if (h.days.isNotEmpty()) update(h, JSONObject().put("days", org.json.JSONArray())) { it.days = emptyList() }
        }
        for (d in week) chips += look.chip(d, d in h.days) {
            val next = week.filter { (it in h.days) != (it == d) }
            val all = if (next.size == 7) emptyList() else next
            update(h, JSONObject().put("days", org.json.JSONArray(all))) { it.days = all }
        }
        days.addView(look.flow(chips))

        val peers = store.habits().filter { it.group == h.group && it.retiredOn == null }.sortedBy { it.order }
        val at = peers.indexOfFirst { it.id == h.id }
        val move = look.panel()
        move.addView(look.heading("Place in the list", if (at >= 0) "${at + 1} of ${peers.size}" else null))
        val r = look.row()
        r.addView(look.button("Move up").apply {
            alpha = if (at > 0) 1f else 0.4f
            setOnClickListener { if (at > 0) swap(h, peers[at - 1]) }
        }, LinearLayout.LayoutParams(0, look.dp(48), 1f))
        r.addView(look.button("Move down").apply {
            alpha = if (at in 0 until peers.size - 1) 1f else 0.4f
            setOnClickListener { if (at in 0 until peers.size - 1) swap(h, peers[at + 1]) }
        }, LinearLayout.LayoutParams(0, look.dp(48), 1f).apply { leftMargin = look.dp(8) })
        move.addView(r)

        val retire = look.panel()
        if (h.retiredOn == null) {
            retire.addView(look.text("Retiring hides this habit from today onwards. Its tick box and every old tick stay in Notion, and you can bring it back.", 14f, Ink.QUIET))
            retire.addView(look.button("Retire this habit").apply {
                setOnClickListener {
                    val today = store.today().toString()
                    update(h, JSONObject().put("retiredOn", today)) { it.retiredOn = today }
                    act.back()
                }
            }, look.wide(48, 12))
        } else {
            retire.addView(look.status(Icon.Kind.DOT, Ink.QUIET, "Retired on ${Days.parse(h.retiredOn)?.let { Days.title(it) } ?: h.retiredOn}"))
            retire.addView(look.button("Bring it back").apply {
                setOnClickListener { update(h, JSONObject().put("retiredOn", JSONObject.NULL)) { it.retiredOn = null } }
            }, look.wide(48, 12))
        }

        val waiting = if (h.propId == null) look.status(Icon.Kind.WAIT, Ink.AMBER, "New. Its tick box is added in Notion when the phone is next online.", 13f) else null
        return page(waiting, name, group, days, move, retire, top = look.backHeader(h.name) { act.back() })
    }

    private fun swap(a: Habit, b: Habit) {
        synchronized(store) {
            val ao = a.order
            a.order = b.order
            b.order = ao
            if (a.order == b.order) b.order += 0.5
            store.saveHabits()
            store.addHabitOp(HabitOp("update", a.id, JSONObject().put("order", a.order)))
            store.addHabitOp(HabitOp("update", b.id, JSONObject().put("order", b.order)))
        }
        Sync.kick()
        act.render()
    }
}

class SettingsScreen(act: MainActivity) : Screen(act) {

    private var checkResult: List<String>? = null
    private var checking = false

    override fun build(): View {
        val nudge = look.panel()
        nudge.addView(look.heading("Evening nudge", if (store.nudgeOn) "on" else "off"))
        nudge.addView(look.flow(listOf(
            look.chip("On", store.nudgeOn) { store.nudgeOn = true; act.askNotifications(); Nudge.schedule(act); act.render() },
            look.chip("Off", !store.nudgeOn) { store.nudgeOn = false; Nudge.schedule(act); act.render() },
        )))
        nudge.addView(look.linkRow("Time", Days.clock(store.nudgeMinutes / 60, store.nudgeMinutes % 60)) {
            TimePickerDialog(act, { _, h, m -> store.nudgeMinutes = h * 60 + m; Nudge.schedule(act); act.render() },
                store.nudgeMinutes / 60, store.nudgeMinutes % 60, false).show()
        })
        nudge.addView(look.text("One reminder a day. It stays silent if the night journal is already done.", 13f, Ink.QUIET))
        if (store.nudgeOn && Build.VERSION.SDK_INT >= 33 && !act.granted(Manifest.permission.POST_NOTIFICATIONS)) {
            nudge.addView(look.status(Icon.Kind.ALERT, Ink.AMBER, "Notifications are off for this app, so the nudge cannot show.", 13f).apply { setPadding(0, look.dp(8), 0, 0) })
        }
        if (store.nudgeOn && !Nudge.exactAllowed(act)) {
            nudge.addView(look.status(Icon.Kind.ALERT, Ink.AMBER, "The phone may deliver it a few minutes late.", 13f).apply { setPadding(0, look.dp(8), 0, 0) })
        }

        val day = look.panel()
        day.addView(look.linkRow("Day ends at", Days.clock(store.dayEndHour, 0)) {
            val hours = arrayOf("Midnight", "1:00 am", "2:00 am", "3:00 am", "4:00 am", "5:00 am", "6:00 am")
            AlertDialog.Builder(act).setTitle("Day ends at")
                .setItems(hours) { _, which -> store.dayEndHour = which; act.render() }.show()
        })
        day.addView(look.text("Before this time, what you log still counts for the day before.", 13f, Ink.QUIET))
        day.addView(look.linkRow("Habits", "${store.habits().count { it.retiredOn == null }}") { act.open(HabitsScreen(act)) })
        day.addView(look.linkRow("Journal questions", "$GUIDED") {
            AlertDialog.Builder(act).setTitle("Journal questions")
                .setMessage(QUESTIONS.take(GUIDED).mapIndexed { i, q -> "${i + 1}. ${q.ask}" }.joinToString("\n") + "\n\nChanging these from the phone is not built yet.")
                .setPositiveButton("OK", null).show()
        })

        val saving = look.panel()
        saving.addView(look.heading("Saving", null))
        val waiting = store.waiting()
        saving.addView(infoRow("Notion", when {
            Sync.lastError != null -> look.status(Icon.Kind.ALERT, Ink.AMBER, "Problem")
            Sync.offline -> look.status(Icon.Kind.WAIT, Ink.AMBER, "No signal")
            store.getLong("lastSyncMs") > 0 -> look.status(Icon.Kind.TICK, Ink.BLUE, "Connected")
            else -> look.status(Icon.Kind.WAIT, Ink.QUIET, "Not yet")
        }))
        saving.addView(infoRow("Last saved", look.text(ago(store.getLong("lastSyncMs")), 14f, Ink.QUIET)))
        saving.addView(infoRow("Waiting to send", look.text("$waiting", 14f, if (waiting > 0) Ink.AMBER else Ink.QUIET, look.bold)))
        for (problem in listOfNotNull(Sync.lastError, store.getString("dayProblem"), store.getString("habitProblem"))) {
            saving.addView(look.text(problem, 13f, Ink.AMBER).apply { setPadding(0, look.dp(6), 0, 0) })
        }
        saving.addView(look.button(if (checking) "Checking" else "Run a check").apply { setOnClickListener { runCheck() } }, look.wide(48, 12))
        checkResult?.let { lines ->
            for (line in lines) {
                val ok = line.startsWith("OK")
                saving.addView(look.status(if (ok) Icon.Kind.TICK else Icon.Kind.ALERT, if (ok) Ink.BLUE else Ink.AMBER, line, 13f).apply { setPadding(0, look.dp(8), 0, 0) })
            }
        }

        val where = look.panel()
        where.addView(look.heading("Where saves go", if (store.practice) "practice" else "real"))
        where.addView(look.flow(listOf(
            look.chip("Practice copy", store.practice) { switchSpace(true) },
            look.chip("Real Log Pose", !store.practice) { switchSpace(false) },
        )))
        where.addView(look.text(
            if (store.practice) "Everything goes to the practice pages in Notion. Your real days are not touched."
            else "Everything goes to your real Log Pose and Habits in Notion.", 13f, Ink.QUIET,
        ).apply { setPadding(0, look.dp(8), 0, 0) })

        val phone = look.panel()
        phone.addView(look.heading("Phone settings", null))
        val mic = act.granted(Manifest.permission.RECORD_AUDIO)
        phone.addView(look.status(if (mic) Icon.Kind.TICK else Icon.Kind.RING, if (mic) Ink.BLUE else Ink.QUIET,
            if (mic) "Microphone: allowed" else "Microphone: the app asks when you first record", 14f))
        val unrestricted = Recorder.batteryUnrestricted(act)
        phone.addView(look.status(if (unrestricted) Icon.Kind.TICK else Icon.Kind.RING, if (unrestricted) Ink.BLUE else Ink.QUIET,
            if (unrestricted) "Battery: Unrestricted" else "Battery: phone default", 14f).apply { setPadding(0, look.dp(8), 0, 0) })
        phone.addView(look.text("If a recording ever shows missing audio, or the nudge is late, set Battery to Unrestricted for this app.", 13f, Ink.QUIET).apply { setPadding(0, look.dp(8), 0, 0) })
        phone.addView(look.button("Open this app's phone settings").apply {
            setOnClickListener { act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${act.packageName}"))) }
        }, look.wide(48, 12))

        val recs = store.sessions().filter { it.kind == "night" }.take(5)
        val recordings = if (recs.isEmpty()) null else look.panel().apply {
            addView(look.heading("Recent recordings", null))
            for (s in recs) {
                addView(look.text(Days.title(LocalDate.parse(s.date)), 14f, Ink.TEXT, look.bold).apply { setPadding(0, look.dp(6), 0, look.dp(2)) })
                addView(verdictLine(look, s))
            }
            addView(look.text("Audio stays on this phone until its words are in Notion, then seven more days.", 13f, Ink.QUIET).apply { setPadding(0, look.dp(8), 0, 0) })
        }

        val version = look.text("Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})\nAndroid ${Build.VERSION.RELEASE}, ${Build.MODEL}", 13f, Ink.QUIET)
        return page(nudge, day, saving, where, phone, recordings, version, top = look.backHeader("Settings") { act.back() })
    }

    private fun infoRow(label: String, value: View): View = look.row().apply {
        minimumHeight = look.dp(40)
        addView(look.text(label, 15f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(value)
    }

    private fun ago(ms: Long): String {
        if (ms <= 0) return "never"
        val minutes = (System.currentTimeMillis() - ms) / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 48 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }

    private fun switchSpace(practice: Boolean) {
        if (store.practice == practice) return
        val message = if (practice) "Switch to the practice copy? Anything still waiting to send to the real pages stays waiting until you switch back."
        else "Switch to your real Log Pose? From now on, ticks and journal entries are saved to your real days in Notion."
        AlertDialog.Builder(act).setMessage(message)
            .setPositiveButton("Switch") { _, _ ->
                store.practice = practice
                checkResult = null
                Sync.kick(0, pull = true)
                act.render()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun runCheck() {
        if (checking) return
        checking = true
        act.render()
        Thread {
            val lines = ArrayList<String>()
            try {
                val r = App.api.get("/check")
                lines += if (r.optBoolean("notion")) "OK: Notion accepts the key" else "Notion does not accept the key"
                if (r.optBoolean("logPose")) lines += "OK: Log Pose can be opened"
                if (r.optBoolean("habits")) lines += "OK: Habits list has ${r.optInt("habitCount")} habits"
                lines += if (r.optBoolean("voice")) "OK: Voice to text is connected" else "Voice to text is not connected"
                val problems = r.optJSONArray("problems").strings()
                lines += problems
            } catch (e: ApiException) {
                lines += if (e.offline) "No signal, so nothing could be checked." else "The server said: ${e.message}"
            }
            act.runOnUiThread {
                checking = false
                checkResult = lines
                act.render()
            }
        }.start()
    }
}
