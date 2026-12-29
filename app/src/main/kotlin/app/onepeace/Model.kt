package app.onepeace

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// The plain data the app works with, and the rules that need no phone to run.
// Nothing in this file touches Android, so all of it is covered by unit tests.

/** Dates and the "day ends at 4 am" rule. */
object Days {
    private val TITLE = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val LONG = DateTimeFormatter.ofPattern("EEEE d MMM", Locale.ENGLISH)

    /** The day an entry counts towards. Before the day-end hour it is still yesterday. */
    fun dayFor(now: LocalDateTime, endHour: Int): LocalDate =
        if (now.hour < endHour) now.toLocalDate().minusDays(1) else now.toLocalDate()

    /** "Wed 30 Dec", the way Log Pose pages are named. */
    fun title(date: LocalDate): String = date.format(TITLE)
    fun longTitle(date: LocalDate): String = date.format(LONG)

    /** "Mon", "Tue" and so on, as the Habits list names days. */
    fun short(day: DayOfWeek): String = day.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)

    fun parse(s: String?): LocalDate? = try { if (s.isNullOrBlank()) null else LocalDate.parse(s.take(10)) } catch (e: Exception) { null }

    /** "6:35 am" */
    fun clock(hour: Int, minute: Int): String {
        val h = if (hour % 12 == 0) 12 else hour % 12
        return "%d:%02d %s".format(h, minute, if (hour < 12) "am" else "pm")
    }
}

val GROUPS = listOf("Morning", "Training", "Detox", "Rituals", "Evening")

data class Habit(
    val id: String,                 // never changes on this phone
    var rowId: String? = null,      // its row in the Habits list in Notion
    var propId: String? = null,     // its tick box in Log Pose
    var name: String,
    var group: String,
    var order: Double = 0.0,
    var bounty: Double = 1.0,
    var days: List<String> = emptyList(),   // empty means every day
    var activeFrom: String? = null,
    var retiredOn: String? = null,
) {
    /** "Smallest promise" sits on its own above the morning habits and has no lantern. */
    val solo: Boolean get() = name.equals("Smallest promise", ignoreCase = true)

    /** Was this habit one to do on that date? */
    fun activeOn(date: LocalDate): Boolean {
        val from = Days.parse(activeFrom)
        val retired = Days.parse(retiredOn)
        if (from != null && date.isBefore(from)) return false
        if (retired != null && !date.isBefore(retired)) return false
        return days.isEmpty() || days.contains(Days.short(date.dayOfWeek))
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("rowId", rowId ?: JSONObject.NULL).put("propId", propId ?: JSONObject.NULL)
        .put("name", name).put("group", group).put("order", order).put("bounty", bounty)
        .put("days", JSONArray(days))
        .put("activeFrom", activeFrom ?: JSONObject.NULL).put("retiredOn", retiredOn ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): Habit = Habit(
            id = o.getString("id"),
            rowId = o.str("rowId"),
            propId = o.str("propId"),
            name = o.optString("name"),
            group = o.optString("group"),
            order = o.optDouble("order", 0.0),
            bounty = o.optDouble("bounty", 1.0),
            days = o.optJSONArray("days").strings(),
            activeFrom = o.str("activeFrom"),
            retiredOn = o.str("retiredOn"),
        )
    }
}

fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).ifEmpty { null }
fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }

/** Habits in the order they show, for one group. */
fun List<Habit>.inGroup(group: String, date: LocalDate): List<Habit> =
    filter { it.group == group && it.activeOn(date) }.sortedBy { it.order }

val MOODS = listOf("-3 Very low", "-2 Low", "-1 A bit low", "0 Steady", "+1 A bit up", "+2 High", "+3 Very high")
val MOOD_WORDS = listOf("Very low", "Low", "A bit low", "Steady", "A bit up", "High", "Very high")
val ENERGIES = listOf("Very low", "Low", "Normal", "High", "Very high")
val FELT_DEFAULT = listOf(
    "😤 Irritable", "😰 Anxious", "🌪️ Racing thoughts", "⚡ Restless", "💸 Impulsive urges",
    "🗣️ Talking fast", "🫥 Flat / numb", "🙈 Withdrawn", "😴 Sluggish", "😢 Teary",
)

/** "😰 Anxious" shows as "Anxious": the app does not use emoji as icons. */
fun plainName(s: String): String = s.replace(Regex("^[^\\p{L}\\p{N}]+"), "").trim()

val TEXT_FIELDS = listOf("Grateful 1", "Grateful 2", "Grateful 3", "Today", "Tomorrow #1", "Tomorrow #2", "Tomorrow #3")

/**
 * Everything logged for one day. `dirty` names the parts changed on the phone that Notion
 * has not confirmed yet. A part that is dirty is never overwritten by what Notion sends.
 */
class DayData(val date: String) {
    var pageId: String? = null
    val ticks = HashMap<String, Boolean>()       // habit id -> ticked
    val text = HashMap<String, String>()         // "Grateful 1", "Today", "Tomorrow #1", ...
    val done = BooleanArray(3)                   // today's top 3 done?
    var mood: Int? = null                        // -3 to 3
    var energy: Int? = null                      // 1 to 5
    val felt = LinkedHashSet<String>()
    var wokeUp: String? = null                   // 2026-12-30T06:35:00+11:00
    var bedtime: String? = null
    var sleepHrs: Double? = null
    var closeout = false                         // the night close-out was finished (kept on the phone)
    val dirty = LinkedHashSet<String>()

    fun ticked(h: Habit) = ticks[h.id] == true

    fun setTick(h: Habit, on: Boolean) { ticks[h.id] = on; dirty += "tick:${h.id}" }
    fun setText(field: String, value: String) { text[field] = value.trim(); dirty += "text:$field" }
    fun setDone(i: Int, on: Boolean) { done[i] = on; dirty += "done:$i" }
    fun setMoodTo(v: Int?) { mood = v; dirty += "mood" }
    fun setEnergyTo(v: Int?) { energy = v; dirty += "energy" }
    fun setFeltTo(v: Collection<String>) { felt.clear(); felt.addAll(v); dirty += "felt" }
    fun setWoke(iso: String?) { wokeUp = iso; dirty += "wokeUp" }
    fun setBed(iso: String?) { bedtime = iso; dirty += "bedtime" }
    fun setSleep(h: Double?) { sleepHrs = h; dirty += "sleep" }

    val journalDone: Boolean get() = closeout || (mood != null && !text["Today"].isNullOrBlank())
    val gratitudeCount: Int get() = (1..3).count { !text["Grateful $it"].isNullOrBlank() }

    /** The dirty parts as the Worker wants them: Notion field name or id -> { t, v }. */
    fun changes(habits: List<Habit>): Pair<JSONObject, Set<String>> {
        val props = JSONObject()
        val sent = LinkedHashSet<String>()
        for (key in dirty) {
            val what = key.substringBefore(':')
            val arg = key.substringAfter(':', "")
            when (what) {
                "tick" -> {
                    // A habit added with no signal has no tick box in Notion yet. Its ticks wait.
                    val prop = habits.firstOrNull { it.id == arg }?.propId ?: continue
                    props.put(prop, item("checkbox", ticks[arg] == true))
                }
                "text" -> props.put(arg, item("text", clip(text[arg] ?: "")))
                "done" -> props.put("Done #${arg.toInt() + 1}", item("checkbox", done[arg.toInt()]))
                "mood" -> props.put("Mood", item("select", mood?.let { MOODS[it + 3] } ?: JSONObject.NULL))
                "energy" -> props.put("Energy", item("select", energy?.let { ENERGIES[it - 1] } ?: JSONObject.NULL))
                "felt" -> props.put("Felt", item("multi", JSONArray(felt.toList())))
                "wokeUp" -> props.put("Woke up", item("date", wokeUp ?: JSONObject.NULL))
                "bedtime" -> props.put("Bedtime", item("date", bedtime ?: JSONObject.NULL))
                "sleep" -> props.put("Sleep (hrs)", item("number", sleepHrs ?: JSONObject.NULL))
                else -> continue
            }
            sent += key
        }
        return props to sent
    }

    /** A stamp of the current value of one part, to tell if it changed while it was being sent. */
    fun stamp(key: String): String {
        val arg = key.substringAfter(':', "")
        return when (key.substringBefore(':')) {
            "tick" -> (ticks[arg] == true).toString()
            "text" -> text[arg] ?: ""
            "done" -> done[arg.toInt()].toString()
            "mood" -> mood.toString()
            "energy" -> energy.toString()
            "felt" -> felt.joinToString("|")
            "wokeUp" -> wokeUp.toString()
            "bedtime" -> bedtime.toString()
            "sleep" -> sleepHrs.toString()
            else -> ""
        }
    }

    /** Takes in what Notion holds for this day, leaving alone anything still waiting to be sent. */
    fun mergeRemote(remote: JSONObject, habits: List<Habit>) {
        pageId = remote.str("id") ?: pageId
        val props = remote.optJSONObject("props") ?: return
        val byId = HashMap<String, JSONObject>()
        for (name in props.keys()) props.optJSONObject(name)?.let { p -> p.str("id")?.let { byId[it] = p } }
        for (h in habits) {
            val p = h.propId?.let { byId[it] } ?: continue
            if ("tick:${h.id}" !in dirty) ticks[h.id] = p.optBoolean("v", false)
        }
        fun value(name: String): JSONObject? = props.optJSONObject(name)
        for (f in TEXT_FIELDS) if ("text:$f" !in dirty) value(f)?.let { text[f] = it.optString("v") }
        for (i in 0..2) if ("done:$i" !in dirty) value("Done #${i + 1}")?.let { done[i] = it.optBoolean("v", false) }
        if ("mood" !in dirty) value("Mood")?.let { p -> mood = MOODS.indexOf(p.str("v")).let { if (it < 0) null else it - 3 } }
        if ("energy" !in dirty) value("Energy")?.let { p -> energy = ENERGIES.indexOf(p.str("v")).let { if (it < 0) null else it + 1 } }
        if ("felt" !in dirty) value("Felt")?.let { felt.clear(); felt.addAll(it.optJSONArray("v").strings()) }
        if ("wokeUp" !in dirty) value("Woke up")?.let { wokeUp = it.str("v") }
        if ("bedtime" !in dirty) value("Bedtime")?.let { bedtime = it.str("v") }
        if ("sleep" !in dirty) value("Sleep (hrs)")?.let { sleepHrs = if (it.isNull("v")) null else it.optDouble("v") }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("date", date).put("pageId", pageId ?: JSONObject.NULL)
        .put("ticks", JSONObject(ticks as Map<*, *>))
        .put("text", JSONObject(text as Map<*, *>))
        .put("done", JSONArray(done.toList()))
        .put("mood", mood ?: JSONObject.NULL).put("energy", energy ?: JSONObject.NULL)
        .put("felt", JSONArray(felt.toList()))
        .put("wokeUp", wokeUp ?: JSONObject.NULL).put("bedtime", bedtime ?: JSONObject.NULL)
        .put("sleepHrs", sleepHrs ?: JSONObject.NULL)
        .put("closeout", closeout)
        .put("dirty", JSONArray(dirty.toList()))

    companion object {
        private fun item(t: String, v: Any) = JSONObject().put("t", t).put("v", v)

        /** Notion text fields hold 2,000 characters. Longer text is cut; the whole of it goes in the page body. */
        fun clip(s: String): String = if (s.length <= 1900) s else s.take(1860).trimEnd() + "… (the rest is in the page below)"

        fun fromJson(o: JSONObject): DayData = DayData(o.getString("date")).apply {
            pageId = o.str("pageId")
            o.optJSONObject("ticks")?.let { t -> for (k in t.keys()) ticks[k] = t.optBoolean(k) }
            o.optJSONObject("text")?.let { t -> for (k in t.keys()) text[k] = t.optString(k) }
            o.optJSONArray("done")?.let { a -> for (i in 0 until minOf(3, a.length())) done[i] = a.optBoolean(i) }
            mood = if (o.isNull("mood")) null else o.optInt("mood")
            energy = if (o.isNull("energy")) null else o.optInt("energy")
            felt.addAll(o.optJSONArray("felt").strings())
            wokeUp = o.str("wokeUp")
            bedtime = o.str("bedtime")
            sleepHrs = if (o.isNull("sleepHrs")) null else o.optDouble("sleepHrs")
            closeout = o.optBoolean("closeout", false)
            dirty.addAll(o.optJSONArray("dirty").strings())
        }
    }
}

/** How a past day looks in the catch-up list. */
data class DayStatus(val habitsLeft: Int, val habitsTotal: Int, val journalLeft: Boolean) {
    val allDone: Boolean get() = habitsLeft == 0 && !journalLeft
    val words: String
        get() = when {
            allDone -> "All done"
            habitsLeft == habitsTotal && journalLeft -> "Nothing logged"
            habitsLeft > 0 && journalLeft -> "$habitsLeft ${if (habitsLeft == 1) "habit" else "habits"} and the night journal left"
            journalLeft -> "Night journal left"
            else -> "$habitsLeft ${if (habitsLeft == 1) "habit" else "habits"} left"
        }
}

fun statusOf(day: DayData?, habits: List<Habit>, date: LocalDate): DayStatus {
    val due = habits.filter { it.activeOn(date) }
    val left = due.count { day?.ticked(it) != true }
    return DayStatus(left, due.size, day?.journalDone != true)
}

/** Hours between going to bed and getting up, to one decimal place. Null if it makes no sense. */
fun sleepHours(bedtimeIso: String?, wokeIso: String?): Double? = try {
    val bed = java.time.OffsetDateTime.parse(bedtimeIso)
    val up = java.time.OffsetDateTime.parse(wokeIso)
    val minutes = java.time.Duration.between(bed, up).toMinutes()
    if (minutes in 30..(20 * 60)) Math.round(minutes / 6.0) / 10.0 else null
} catch (e: Exception) {
    null
}
