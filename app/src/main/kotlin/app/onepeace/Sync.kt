package app.onepeace

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        api = Api(BuildConfig.WORKER_URL, BuildConfig.APP_KEY) { store.space }
        Sync.init(this)
        Recorder.repairCutOff(store)
        Nudge.schedule(this)
        Sync.kick()
    }

    companion object {
        lateinit var store: Store
        lateinit var api: Api
    }
}

/**
 * Sends what is waiting on the phone to Notion, and brings back what Notion holds.
 *
 * Everything is saved on the phone first, so the app works with no signal. This runs
 * whenever something changes, when the app opens, and when signal comes back. One run
 * at a time, on its own thread, in this order:
 *   1. changes to the habit list   2. recordings -> words -> suggested entries
 *   3. changed days                4. full journal text into the day's page
 *   5. read the last two weeks back from Notion
 */
object Sync {
    private lateinit var context: Context
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val uploads = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private var pending: ScheduledFuture<*>? = null
    private val listeners = LinkedHashSet<() -> Unit>()

    @Volatile var working = false
    @Volatile var offline = false
    @Volatile var lastError: String? = null
    @Volatile var forcePull = true

    private val store get() = App.store
    private val api get() = App.api

    fun init(c: Context) { context = c.applicationContext }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = main.post { listeners.toList().forEach { it() } }

    /** Ask for a run soon. Several asks close together become one run. */
    @Synchronized fun kick(delayMs: Long = 600, pull: Boolean = false) {
        if (pull) forcePull = true
        pending?.cancel(false)
        pending = worker.schedule({ runOnce() }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun runOnce() {
        working = true
        changed()
        try {
            run()
            offline = false
            lastError = null
            store.put("lastSyncMs", System.currentTimeMillis())
        } catch (e: ApiException) {
            offline = e.offline
            lastError = when {
                e.offline -> null
                e.status == 401 -> "The server did not accept this app's key."
                else -> e.message
            }
        } catch (e: Exception) {
            lastError = "Something went wrong while saving: ${e.javaClass.simpleName}"
        } finally {
            working = false
            // With signal and a refusal, trying again straight away would only repeat it.
            if (store.waiting() > 0) SyncJob.schedule(context, if (lastError != null) 30 * 60_000L else 30_000L)
            changed()
        }
    }

    private fun run() {
        sendHabitOps()
        refreshHabits()
        processRecordings()
        pushDays()
        sendTranscripts()
        pull()
        tidyOldAudio()
    }

    // ---------- 1. Habit list ----------

    private fun sendHabitOps() {
        while (true) {
            val op = synchronized(store) { store.habitOps().firstOrNull() } ?: break
            val habit = store.habits().firstOrNull { it.id == op.habitId }
            if (habit != null) {
                try {
                    when (op.op) {
                        "add" -> {
                            val r = api.post("/habits", JSONObject(op.body.toString()).put("op", "add"))
                            synchronized(store) {
                                habit.rowId = r.str("rowId"); habit.propId = r.str("propId")
                                store.saveHabits()
                            }
                        }
                        "rename" -> if (habit.rowId != null) {
                            api.post("/habits", JSONObject().put("op", "rename").put("rowId", habit.rowId)
                                .put("propId", habit.propId ?: JSONObject.NULL).put("name", op.body.optString("name")))
                        }
                        "update" -> if (habit.rowId != null) {
                            api.post("/habits", JSONObject(op.body.toString()).put("op", "update").put("rowId", habit.rowId))
                        }
                    }
                } catch (e: ApiException) {
                    // Notion said no to this change (for example the name is taken). Keep going
                    // with the rest, and say so. Anything else stops the run to try again later.
                    if (e.status in 400..499 && e.status != 401 && e.status != 429) {
                        store.put("habitProblem", "A habit change was not saved: ${e.message}")
                    } else throw e
                }
            }
            synchronized(store) { store.habitOps().remove(op); store.saveHabitOps() }
            forcePull = true
        }
    }

    private fun refreshHabits() {
        val stale = System.currentTimeMillis() - store.getLong("habitsAtMs") > 60 * 60_000L
        if (!forcePull && !stale && store.habits().isNotEmpty()) return
        val r = api.get("/habits")
        synchronized(store) {
            store.mergeHabits(r.optJSONArray("habits") ?: JSONArray())
            val fields = r.optJSONArray("fields")
            if (fields != null) for (i in 0 until fields.length()) {
                val f = fields.getJSONObject(i)
                if (f.optString("name") == "Felt") f.optJSONArray("options")?.let { store.put("feltOptions", it) }
            }
            store.put("habitsAtMs", System.currentTimeMillis())
        }
        changed()
    }

    // ---------- 2. Recordings ----------

    private fun processRecordings() {
        for (s in store.sessions().filter { it.state == "RECORDED" }.sortedBy { it.startWallMs }) {
            val wav = store.audioFile(s.id)
            if (s.pieces == null) {
                s.pieces = if (wav.exists()) cutPieces(wav, s).toMutableList() else ArrayList()
                store.saveSession(s)
            }
            val todo = s.pieces!!.filter { !it.quiet && it.text == null }
            // Three at a time. Each piece is saved the moment its words come back, so a
            // dropped connection only repeats the pieces that were in the air.
            val jobs = todo.map { piece ->
                uploads.submit(Callable {
                    val words = api.transcribe(Wav.slice(wav, piece.start, piece.end))
                    synchronized(s) { piece.text = words; store.saveSession(s) }
                    changed()
                })
            }
            var failure: Exception? = null
            for (job in jobs) try { job.get() } catch (e: Exception) { failure = (e.cause as? Exception) ?: e }
            failure?.let { throw it }

            if (s.kind == "night" && !s.suggested) {
                val sections = maxOf(s.marks.size, 1)
                val texts = sectionTexts(s.pieces!!, sections)
                if (texts.any { it.isNotBlank() }) {
                    try {
                        val keys = QUESTIONS.take(sections).map { it.key }
                        val r = api.post("/extract", extractRequest(texts, keys, store.top3(LocalDate.parse(s.date)), store.feltOptions()))
                        if (r.optBoolean("ok")) s.entries.takeSuggestions(r)
                    } catch (e: ApiException) {
                        if (e.offline) throw e
                        // The suggester failed. The check screen still opens, with the words
                        // shown and plain taps to fill in.
                    }
                } else {
                    s.problem = "No speech was found in this recording."
                }
                if (s.entries.talk.isBlank()) s.entries.talk = s.talkText()
                s.suggested = true
            }
            if (s.kind == "top3") {
                fillTop3(s)
                s.state = "SAVED"; s.transcriptSent = true; s.savedAtMs = System.currentTimeMillis()
            } else {
                s.state = "READY"
            }
            store.saveSession(s)
            changed()
        }
    }

    /** A spoken top three for the morning: split into items and saved as last night's "tomorrow" fields. */
    private fun fillTop3(s: Session) {
        val said = sectionTexts(s.pieces!!, 1).firstOrNull().orEmpty()
        if (said.isBlank()) { s.problem = "No speech was found. Try again somewhere quieter, or type them."; return }
        var items = listOf(said)
        try {
            val r = api.post("/extract", JSONObject().put("kind", "list").put("text", said).put("max", 3))
            if (r.optBoolean("ok")) items = r.optJSONArray("items").strings().ifEmpty { items }
        } catch (e: ApiException) {
            if (e.offline) throw e
        }
        synchronized(store) {
            val before = store.day(LocalDate.parse(s.date).minusDays(1))
            items.take(3).forEachIndexed { i, t -> before.setText("Tomorrow #${i + 1}", t) }
            store.saveDay(before)
        }
    }

    private fun cutPieces(wav: File, s: Session): List<Piece> {
        val frames = ((wav.length() - Wav.HEADER_BYTES) / 2).coerceAtLeast(0)
        val loud = FloatArray((frames / Chunker.WINDOW).toInt())
        RandomAccessFile(wav, "r").use { raf ->
            raf.seek(Wav.HEADER_BYTES.toLong())
            val bytes = ByteArray(Chunker.WINDOW * 2 * 50)     // one second at a time
            val shorts = ShortArray(Chunker.WINDOW * 50)
            var w = 0
            while (w < loud.size) {
                val want = minOf(50, loud.size - w)
                raf.readFully(bytes, 0, want * Chunker.WINDOW * 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts, 0, want * Chunker.WINDOW)
                val part = Chunker.loudness(shorts, want * Chunker.WINDOW)
                System.arraycopy(part, 0, loud, w, want)
                w += want
            }
        }
        return Chunker.cut(loud, s.marks.map { (it / Chunker.WINDOW).toInt() })
    }

    // ---------- 3. Days ----------

    private fun pushDays() {
        for (day in store.dirtyDays()) pushDay(day)
    }

    private fun pushDay(day: DayData, evenIfEmpty: Boolean = false) {
        val props: JSONObject
        val sent: Set<String>
        val stamps: Map<String, String>
        synchronized(store) {
            val c = day.changes(store.habits())
            props = c.first; sent = c.second
            stamps = sent.associateWith { day.stamp(it) }
        }
        if (sent.isEmpty() && !evenIfEmpty) return
        val date = LocalDate.parse(day.date)
        val r = try {
            api.post("/day", JSONObject().put("date", day.date).put("title", Days.title(date))
                .put("pageId", day.pageId ?: JSONObject.NULL).put("props", props))
        } catch (e: ApiException) {
            if (e.status in 400..499 && e.status != 401 && e.status != 429) {
                // Notion refused this day's save. Leave it waiting, say so, and carry on with other days.
                store.put("dayProblem", "Notion did not take a save for ${Days.title(date)}: ${e.message}")
                return
            }
            throw e
        }
        synchronized(store) {
            day.pageId = r.str("pageId") ?: day.pageId
            // Only clear what has not changed again while it was being sent.
            for (k in sent) if (day.stamp(k) == stamps[k]) day.dirty.remove(k)
            store.saveDay(day)
            store.put("dayProblem", null)
        }
        changed()
    }

    // ---------- 4. Full journal text ----------

    private fun sendTranscripts() {
        for (s in store.sessions().filter { it.state == "SAVED" && !it.transcriptSent }) {
            val text = s.transcript()
            if (text.isNotBlank()) {
                val day = store.day(LocalDate.parse(s.date))
                if (day.pageId == null) pushDay(day, evenIfEmpty = true)
                val pageId = day.pageId ?: continue
                val at = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(s.startWallMs)).lowercase(Locale.ENGLISH)
                api.post("/day/journal", JSONObject().put("pageId", pageId).put("heading", "Journal, spoken $at").put("text", text))
            }
            s.transcriptSent = true
            store.saveSession(s)
        }
    }

    // ---------- 5. Read back ----------

    private fun pull() {
        val since = System.currentTimeMillis() - store.getLong("pulledAtMs")
        if (!forcePull && since < 5 * 60_000L) return
        val today = store.today()
        val r = api.get("/days?from=${today.minusDays(15)}&to=${today.plusDays(1)}")
        val days = r.optJSONArray("days") ?: JSONArray()
        synchronized(store) {
            val habits = store.habits()
            for (i in 0 until days.length()) {
                val remote = days.getJSONObject(i)
                val date = Days.parse(remote.optString("date")) ?: continue
                val day = store.day(date)
                day.mergeRemote(remote, habits)
                store.saveDay(day)
            }
            store.put("pulledAtMs", System.currentTimeMillis())
        }
        forcePull = false
        changed()
    }

    /** Audio stays on the phone until its words are in Notion, then seven more days. */
    private fun tidyOldAudio() {
        val cutoff = System.currentTimeMillis() - 7 * 24 * 3600_000L
        for (s in store.sessions()) {
            if (s.state == "SAVED" && s.transcriptSent && s.savedAtMs in 1 until cutoff) store.deleteSession(s.id)
        }
    }
}

/** Android runs this when signal is back, so waiting changes go out without opening the app. */
class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Sync.kick(0)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    companion object {
        fun schedule(context: Context, afterMs: Long = 30_000L) {
            val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            val job = JobInfo.Builder(7, ComponentName(context, SyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(afterMs)
                .setPersisted(true)
                .build()
            try { js.schedule(job) } catch (e: Exception) { /* the next app open sends it instead */ }
        }
    }
}
