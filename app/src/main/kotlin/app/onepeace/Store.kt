package app.onepeace

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

/**
 * Everything the app remembers, kept as small files on the phone. Each save writes a
 * spare file and swaps it in, so a kill mid-save cannot leave half a file.
 *
 * The practice copies and the real Notion pages each have their own folder, so switching
 * between them can never mix the two.
 */
class Store(private val context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // ---------- Settings ----------

    var practice: Boolean
        get() = prefs.getBoolean("practice", true)
        set(v) { prefs.edit().putBoolean("practice", v).apply(); reload() }
    var nudgeOn: Boolean
        get() = prefs.getBoolean("nudgeOn", true)
        set(v) = prefs.edit().putBoolean("nudgeOn", v).apply()
    var nudgeMinutes: Int               // minutes after midnight; 8 pm to begin with
        get() = prefs.getInt("nudgeMinutes", 20 * 60)
        set(v) = prefs.edit().putInt("nudgeMinutes", v).apply()
    var dayEndHour: Int
        get() = prefs.getInt("dayEndHour", 4)
        set(v) = prefs.edit().putInt("dayEndHour", v).apply()
    var askedNotifications: Boolean
        get() = prefs.getBoolean("askedNotifications", false)
        set(v) = prefs.edit().putBoolean("askedNotifications", v).apply()

    val space: String get() = if (practice) "practice" else "real"

    private fun dir(): File = File(context.filesDir, "space-$space").apply { mkdirs() }
    private fun daysDir(): File = File(dir(), "days").apply { mkdirs() }
    private fun sessionsDir(): File = File(dir(), "sessions").apply { mkdirs() }

    /** Audio sits where Android keeps app files that are not backed up or shared. */
    fun audioDir(): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "recordings-$space").apply { mkdirs() }
    fun audioFile(sessionId: String): File = File(audioDir(), "$sessionId.wav")

    // ---------- In memory, loaded once per space ----------

    private var habitsCache: MutableList<Habit>? = null
    private val dayCache = HashMap<String, DayData>()
    private var opsCache: MutableList<HabitOp>? = null
    private var stateCache: JSONObject? = null

    @Synchronized private fun reload() {
        habitsCache = null; dayCache.clear(); opsCache = null; stateCache = null
    }

    fun today(now: LocalDateTime = LocalDateTime.now()): LocalDate = Days.dayFor(now, dayEndHour)

    // ---------- Habits ----------

    @Synchronized fun habits(): List<Habit> {
        habitsCache?.let { return it }
        val list = ArrayList<Habit>()
        readJson(File(dir(), "habits.json"))?.optJSONArray("habits")?.let { a ->
            for (i in 0 until a.length()) list += Habit.fromJson(a.getJSONObject(i))
        }
        habitsCache = list
        return list
    }

    @Synchronized fun saveHabits() {
        val list = habitsCache ?: return
        writeJson(File(dir(), "habits.json"), JSONObject().put("habits", JSONArray(list.map { it.toJson() })))
    }

    /** Takes in the habit list from Notion. A habit with changes still waiting is left as it is on the phone. */
    @Synchronized fun mergeHabits(remote: JSONArray) {
        val list = habits() as MutableList<Habit>
        val waiting = habitOps().map { it.habitId }.toSet()
        val seen = HashSet<String>()
        for (i in 0 until remote.length()) {
            val r = remote.getJSONObject(i)
            val rowId = r.optString("rowId")
            seen += rowId
            val mine = list.firstOrNull { it.rowId == rowId }
            if (mine == null) {
                list += Habit(
                    id = rowId, rowId = rowId, propId = r.str("propId"), name = r.optString("name"), group = r.optString("group"),
                    order = r.optDouble("order", 0.0), bounty = r.optDouble("bounty", 1.0), days = r.optJSONArray("days").strings(),
                    activeFrom = r.str("activeFrom"), retiredOn = r.str("retiredOn"),
                )
            } else if (mine.id !in waiting) {
                mine.propId = r.str("propId") ?: mine.propId
                mine.name = r.optString("name"); mine.group = r.optString("group")
                mine.order = r.optDouble("order", 0.0); mine.bounty = r.optDouble("bounty", 1.0)
                mine.days = r.optJSONArray("days").strings()
                mine.activeFrom = r.str("activeFrom"); mine.retiredOn = r.str("retiredOn")
            } else if (mine.propId == null) {
                mine.propId = r.str("propId")
            }
        }
        // A row deleted in Notion by hand goes from the phone too, unless it was never sent.
        list.removeAll { it.rowId != null && it.rowId !in seen && it.id !in waiting }
        saveHabits()
    }

    @Synchronized fun habitOps(): MutableList<HabitOp> {
        opsCache?.let { return it }
        val list = ArrayList<HabitOp>()
        readJson(File(dir(), "habit-ops.json"))?.optJSONArray("ops")?.let { a ->
            for (i in 0 until a.length()) list += HabitOp.fromJson(a.getJSONObject(i))
        }
        opsCache = list
        return list
    }

    @Synchronized fun saveHabitOps() {
        writeJson(File(dir(), "habit-ops.json"), JSONObject().put("ops", JSONArray(habitOps().map { it.toJson() })))
    }

    @Synchronized fun addHabitOp(op: HabitOp) { habitOps() += op; saveHabitOps() }

    fun newHabitId(): String = "new-" + UUID.randomUUID().toString()

    // ---------- Days ----------

    @Synchronized fun day(date: LocalDate): DayData {
        val key = date.toString()
        dayCache[key]?.let { return it }
        val day = readJson(File(daysDir(), "$key.json"))?.let { DayData.fromJson(it) } ?: DayData(key)
        dayCache[key] = day
        return day
    }

    @Synchronized fun dayIfKnown(date: LocalDate): DayData? {
        val key = date.toString()
        dayCache[key]?.let { return it }
        return if (File(daysDir(), "$key.json").exists()) day(date) else null
    }

    @Synchronized fun saveDay(day: DayData) {
        dayCache[day.date] = day
        writeJson(File(daysDir(), "${day.date}.json"), day.toJson())
    }

    /** Days with something still to send, oldest first. */
    @Synchronized fun dirtyDays(): List<DayData> {
        val names = daysDir().list()?.filter { it.endsWith(".json") }?.sorted() ?: emptyList()
        return names.mapNotNull { Days.parse(it.removeSuffix(".json")) }.map { day(it) }.filter { it.dirty.isNotEmpty() }
    }

    /** Today's top three are the "tomorrow" fields of the day before. */
    fun top3(date: LocalDate): List<String> {
        val before = dayIfKnown(date.minusDays(1))
        return (1..3).map { before?.text?.get("Tomorrow #$it") ?: "" }
    }

    // ---------- Recordings ----------

    @Synchronized fun sessions(): List<Session> =
        (sessionsDir().listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { f -> readJson(f)?.let { try { Session.fromJson(it) } catch (e: Exception) { null } } }
            .sortedByDescending { it.startWallMs }

    @Synchronized fun session(id: String): Session? =
        readJson(File(sessionsDir(), "$id.json"))?.let { try { Session.fromJson(it) } catch (e: Exception) { null } }

    @Synchronized fun saveSession(s: Session) = writeJson(File(sessionsDir(), "${s.id}.json"), s.toJson())

    @Synchronized fun deleteSession(id: String) {
        File(sessionsDir(), "$id.json").delete()
        audioFile(id).delete()
    }

    // ---------- Small facts about saving ----------

    @Synchronized private fun state(): JSONObject {
        stateCache?.let { return it }
        val s = readJson(File(dir(), "state.json")) ?: JSONObject()
        stateCache = s
        return s
    }

    @Synchronized fun getLong(key: String): Long = state().optLong(key, 0)
    @Synchronized fun getString(key: String): String? = state().str(key)
    @Synchronized fun put(key: String, value: Any?) {
        state().put(key, value ?: JSONObject.NULL)
        writeJson(File(dir(), "state.json"), state())
    }

    @Synchronized fun feltOptions(): List<String> =
        state().optJSONArray("feltOptions").strings().ifEmpty { FELT_DEFAULT }

    /** How many things are waiting to go to Notion. */
    @Synchronized fun waiting(): Int =
        dirtyDays().sumOf { it.dirty.size } + habitOps().size +
            sessions().count { it.state == "RECORDED" || (it.state == "SAVED" && !it.transcriptSent) }

    // ---------- Files ----------

    private fun readJson(file: File): JSONObject? = try {
        if (file.exists()) JSONObject(file.readText()) else null
    } catch (e: Exception) {
        null
    }

    private fun writeJson(file: File, json: JSONObject) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
