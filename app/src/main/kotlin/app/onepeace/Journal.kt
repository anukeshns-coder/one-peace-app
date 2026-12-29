package app.onepeace

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

// The spoken night journal: its questions, how a recording is cut into pieces for
// speech-to-text, and how the words become entries. No Android in this file.

/** One step of the night walk. `key` is what the Worker's entry-suggester calls it. */
data class Question(val key: String, val ask: String, val short: String)

/** The six guided questions, then open talk. Change the list here to change the walk. */
val QUESTIONS = listOf(
    Question("gratitude", "What are three good things from today?", "Three good things"),
    Question("top3done", "Did today's top three get done?", "Today's top 3 done?"),
    Question("tomorrow", "What are tomorrow's top three?", "Tomorrow's top 3"),
    Question("mood", "How was your mood?", "Mood"),
    Question("energy", "And your energy?", "Energy"),
    Question("felt", "Did anything show up today?", "What showed up"),
    Question("talk", "Talk about your day", "Talk about the day"),
)
const val GUIDED = 6   // the first six light a lantern each

/** One stretch of a recording to send for speech-to-text. Frames are samples at 16 kHz. */
data class Piece(val section: Int, val start: Long, val end: Long, var text: String? = null, var quiet: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("section", section).put("start", start).put("end", end)
        .put("text", text ?: JSONObject.NULL).put("quiet", quiet)

    companion object {
        fun fromJson(o: JSONObject) = Piece(o.getInt("section"), o.getLong("start"), o.getLong("end"), o.str("text"), o.optBoolean("quiet"))
    }
}

object Chunker {
    const val RATE = 16_000
    const val WINDOW = 320                 // 20 ms
    private const val TARGET_S = 28
    private const val MIN_S = 18
    private const val MAX_S = 30
    private const val SPEECH_FLOOR = 180.0 // about -45 dB: quieter than this is never speech
    private const val MIN_SPEECH_WINDOWS = 15   // 0.3 s of speech, or the piece is dropped

    /** Loudness (RMS) of each 20 ms window. */
    fun loudness(samples: ShortArray, count: Int = samples.size): FloatArray {
        val out = FloatArray(count / WINDOW)
        for (w in out.indices) {
            var sum = 0.0
            val base = w * WINDOW
            for (i in 0 until WINDOW) { val s = samples[base + i].toDouble(); sum += s * s }
            out[w] = sqrt(sum / WINDOW).toFloat()
        }
        return out
    }

    /** The level above which a window counts as speech: well above this recording's background. */
    fun speechLevel(loud: FloatArray): Double {
        if (loud.isEmpty()) return SPEECH_FLOOR
        val sorted = loud.copyOf().also { it.sort() }
        val background = sorted[(sorted.size * 0.10).toInt().coerceAtMost(sorted.size - 1)].toDouble()
        val loudest = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.size - 1)].toDouble()
        // Three times the background, but never more than a quarter of the loud parts: a short
        // answer with no pause in it has no quiet stretch to measure, and must not be dropped.
        return maxOf(SPEECH_FLOOR, minOf(background * 3.0, loudest / 4.0))
    }

    /**
     * Cuts a recording into pieces of up to 30 seconds. Cuts fall at the quietest moment
     * near 28 seconds, and always where the speaker moved to the next question (`marks`:
     * the window at which each section starts, first one 0). Pieces with almost no speech
     * are marked quiet and are not sent: speech-to-text makes up words for silence.
     */
    fun cut(loud: FloatArray, marks: List<Int>): List<Piece> {
        val level = speechLevel(loud)
        val perSecond = RATE / WINDOW
        val pieces = ArrayList<Piece>()
        val starts = marks.ifEmpty { listOf(0) }
        for (s in starts.indices) {
            var from = starts[s].coerceIn(0, loud.size)
            val sectionEnd = (if (s + 1 < starts.size) starts[s + 1] else loud.size).coerceIn(from, loud.size)
            while (from < sectionEnd) {
                var to = sectionEnd
                if (sectionEnd - from > MAX_S * perSecond) {
                    // Find the quietest 0.3 s between 18 and 30 seconds in, nearest 28 s on ties.
                    var best = from + TARGET_S * perSecond
                    var bestScore = Double.MAX_VALUE
                    val lo = from + MIN_S * perSecond
                    val hi = minOf(from + MAX_S * perSecond, sectionEnd) - 15
                    var w = lo
                    while (w <= hi) {
                        var sum = 0.0
                        for (i in 0 until 15) sum += loud[w + i]
                        val distance = Math.abs(w - (from + TARGET_S * perSecond)) / (perSecond * 10.0)
                        val score = sum / 15 * (1.0 + distance * 0.2)
                        if (score < bestScore) { bestScore = score; best = w + 7 }
                        w += 5
                    }
                    to = best
                }
                var speech = 0
                for (w2 in from until to) if (loud[w2] > level) speech++
                pieces += Piece(s, from.toLong() * WINDOW, to.toLong() * WINDOW, quiet = speech < MIN_SPEECH_WINDOWS)
                from = to
            }
        }
        return pieces
    }
}

/** What speech-to-text often invents for near-silence. A piece that is only this is dropped. */
private val STOCK = setOf(
    "thank you", "thank you.", "thanks for watching", "thanks for watching.", "thank you for watching",
    "thank you for watching.", "you", "bye", "bye.", ".", "subtitles by the amara.org community",
)

fun usable(text: String?): String {
    val t = (text ?: "").trim()
    return if (t.lowercase() in STOCK) "" else t
}

/** The words of each section, in order, from the pieces that have come back. */
fun sectionTexts(pieces: List<Piece>, sections: Int): List<String> =
    (0 until sections).map { s -> pieces.filter { it.section == s }.map { usable(it.text) }.filter { it.isNotEmpty() }.joinToString(" ") }

/** What the entry-suggester is sent. With no "next question" taps it is one block called "all". */
fun extractRequest(texts: List<String>, keys: List<String>, top3: List<String>, feltOptions: List<String>): JSONObject {
    val sections = JSONArray()
    val single = keys.size <= 1
    texts.forEachIndexed { i, t ->
        if (t.isNotBlank()) sections.put(JSONObject().put("q", if (single) "all" else keys.getOrElse(i) { "talk" }).put("text", t))
    }
    return JSONObject().put("kind", "night").put("top3", JSONArray(top3)).put("feltOptions", JSONArray(feltOptions)).put("sections", sections)
}

/** The entries of one night, as heard, tapped or typed, before they are saved to the day. */
class NightEntries {
    val gratitudes = arrayOf("", "", "")
    val done = arrayOfNulls<Boolean>(3)
    val tomorrow = arrayOf("", "", "")
    var mood: Int? = null
    var energy: Int? = null
    val felt = LinkedHashSet<String>()
    var talk = ""

    /** Fills in from the suggester's answer. Anything already set by a tap is kept. */
    fun takeSuggestions(o: JSONObject) {
        o.optJSONArray("gratitudes").strings().take(3).forEachIndexed { i, s -> if (gratitudes[i].isBlank()) gratitudes[i] = s }
        o.optJSONArray("tomorrow").strings().take(3).forEachIndexed { i, s -> if (tomorrow[i].isBlank()) tomorrow[i] = s }
        o.optJSONArray("done")?.let { a -> for (i in 0 until minOf(3, a.length())) if (done[i] == null && !a.isNull(i)) done[i] = a.optBoolean(i) }
        if (mood == null && !o.isNull("mood")) o.optInt("mood", 99).let { if (it in -3..3) mood = it }
        if (energy == null && !o.isNull("energy")) o.optInt("energy", 99).let { if (it in 1..5) energy = it }
        if (felt.isEmpty()) felt.addAll(o.optJSONArray("felt").strings())
    }

    /** Starts from what the day already holds, so a second look does not wipe a first. */
    fun takeDay(day: DayData) {
        for (i in 0..2) {
            gratitudes[i] = day.text["Grateful ${i + 1}"] ?: ""
            tomorrow[i] = day.text["Tomorrow #${i + 1}"] ?: ""
            if (day.done[i]) done[i] = true
        }
        mood = day.mood
        energy = day.energy
        felt.addAll(day.felt)
        talk = day.text["Today"] ?: ""
    }

    /** Writes the entries onto the day. Only parts that differ are marked for sending. */
    fun saveTo(day: DayData) {
        for (i in 0..2) {
            if ((day.text["Grateful ${i + 1}"] ?: "") != gratitudes[i].trim()) day.setText("Grateful ${i + 1}", gratitudes[i])
            if ((day.text["Tomorrow #${i + 1}"] ?: "") != tomorrow[i].trim()) day.setText("Tomorrow #${i + 1}", tomorrow[i])
            val d = done[i] == true
            if (day.done[i] != d) day.setDone(i, d)
        }
        if (day.mood != mood) day.setMoodTo(mood)
        if (day.energy != energy) day.setEnergyTo(energy)
        if (day.felt.toList() != felt.toList()) day.setFeltTo(felt)
        if ((day.text["Today"] ?: "") != talk.trim()) day.setText("Today", talk)
        day.closeout = true
    }

    fun toJson(): JSONObject = JSONObject()
        .put("gratitudes", JSONArray(gratitudes.toList())).put("tomorrow", JSONArray(tomorrow.toList()))
        .put("done", JSONArray(done.map { it ?: JSONObject.NULL }))
        .put("mood", mood ?: JSONObject.NULL).put("energy", energy ?: JSONObject.NULL)
        .put("felt", JSONArray(felt.toList())).put("talk", talk)

    companion object {
        fun fromJson(o: JSONObject?): NightEntries = NightEntries().apply {
            if (o == null) return@apply
            o.optJSONArray("gratitudes").strings().take(3).forEachIndexed { i, s -> gratitudes[i] = s }
            o.optJSONArray("tomorrow").strings().take(3).forEachIndexed { i, s -> tomorrow[i] = s }
            o.optJSONArray("done")?.let { a -> for (i in 0 until minOf(3, a.length())) done[i] = if (a.isNull(i)) null else a.optBoolean(i) }
            mood = if (o.isNull("mood")) null else o.optInt("mood")
            energy = if (o.isNull("energy")) null else o.optInt("energy")
            felt.addAll(o.optJSONArray("felt").strings())
            talk = o.optString("talk")
        }
    }
}

enum class Verdict { WHOLE, GAPS, SILENT, EMPTY }

/**
 * One recording and everything that happens to it afterwards. It is saved to the phone at
 * every step, so closing the app or losing signal never loses a recording or its words.
 *
 *   RECORDING -> RECORDED -> (pieces sent for speech-to-text) -> READY (to check) -> SAVED
 */
class Session(val id: String, val date: String, val kind: String) {
    var state = "RECORDING"
    var startWallMs = 0L
    var clockMs = 0L              // how long the recorder ran, not counting pauses
    var frames = 0L               // samples of audio saved
    var zeroFrames = 0L           // samples of pure digital silence: Android blocked the microphone
    var silencedEvents = 0
    var readErrors = 0
    var recovered = false         // the app was closed mid-recording and the file was repaired
    var stopReason = ""
    val marks = ArrayList<Long>() // the frame at which each section starts (first is 0)
    var pieces: MutableList<Piece>? = null
    var entries = NightEntries()  // taps during the walk, then the suggestions, then the fixes
    var suggested = false         // the suggester has answered (or failed, and taps are used)
    var transcriptSent = false    // the full words are in the day's page in Notion
    var savedAtMs = 0L
    var problem: String? = null

    val audioMs: Long get() = frames * 1000 / Chunker.RATE
    val missingMs: Long get() = (clockMs - audioMs).coerceAtLeast(0)
    private val tolerance: Long get() = maxOf(2_000L, clockMs / 200)

    /** Whole, or honest about what is missing. Compares the audio saved with the time the recorder ran. */
    val verdict: Verdict
        get() = when {
            frames == 0L -> Verdict.EMPTY
            missingMs > tolerance -> Verdict.GAPS
            zeroFrames * 1000 / Chunker.RATE > tolerance -> Verdict.SILENT
            else -> Verdict.WHOLE
        }

    val piecesDone: Int get() = pieces?.count { it.quiet || it.text != null } ?: 0
    val transcribed: Boolean get() = pieces != null && pieces!!.all { it.quiet || it.text != null }

    /** The whole transcript with a line for each question that was answered. */
    fun transcript(): String {
        val p = pieces ?: return ""
        val texts = sectionTexts(p, maxOf(marks.size, 1))
        if (marks.size <= 1) return texts.firstOrNull() ?: ""
        return texts.mapIndexedNotNull { i, t -> if (t.isBlank()) null else "${QUESTIONS.getOrNull(i)?.short ?: "More"}: $t" }.joinToString("\n\n")
    }

    /** The open talk: the last section when questions were stepped through, otherwise everything. */
    fun talkText(): String {
        val p = pieces ?: return ""
        val texts = sectionTexts(p, maxOf(marks.size, 1))
        if (marks.size <= 1) return texts.firstOrNull() ?: ""
        val talkAt = QUESTIONS.indexOfFirst { it.key == "talk" }
        return texts.getOrElse(talkAt) { "" }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("date", date).put("kind", kind).put("state", state)
        .put("startWallMs", startWallMs).put("clockMs", clockMs).put("frames", frames).put("zeroFrames", zeroFrames)
        .put("silencedEvents", silencedEvents).put("readErrors", readErrors).put("recovered", recovered)
        .put("stopReason", stopReason).put("marks", JSONArray(marks))
        .put("pieces", pieces?.let { list -> JSONArray(list.map { it.toJson() }) } ?: JSONObject.NULL)
        .put("entries", entries.toJson()).put("suggested", suggested).put("transcriptSent", transcriptSent)
        .put("savedAtMs", savedAtMs).put("problem", problem ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): Session = Session(o.getString("id"), o.getString("date"), o.optString("kind", "night")).apply {
            state = o.optString("state", "RECORDED")
            startWallMs = o.optLong("startWallMs"); clockMs = o.optLong("clockMs")
            frames = o.optLong("frames"); zeroFrames = o.optLong("zeroFrames")
            silencedEvents = o.optInt("silencedEvents"); readErrors = o.optInt("readErrors")
            recovered = o.optBoolean("recovered"); stopReason = o.optString("stopReason")
            o.optJSONArray("marks")?.let { a -> for (i in 0 until a.length()) marks += a.optLong(i) }
            o.optJSONArray("pieces")?.let { a -> pieces = (0 until a.length()).map { Piece.fromJson(a.getJSONObject(it)) }.toMutableList() }
            entries = NightEntries.fromJson(o.optJSONObject("entries"))
            suggested = o.optBoolean("suggested"); transcriptSent = o.optBoolean("transcriptSent")
            savedAtMs = o.optLong("savedAtMs"); problem = o.str("problem")
        }
    }
}

/** A change to the habit list, waiting to be sent to Notion. Sent in the order they were made. */
data class HabitOp(val op: String, val habitId: String, val body: JSONObject) {
    fun toJson(): JSONObject = JSONObject().put("op", op).put("habitId", habitId).put("body", body)

    companion object {
        fun fromJson(o: JSONObject) = HabitOp(o.getString("op"), o.getString("habitId"), o.getJSONObject("body"))
    }
}

object Fmt {
    /** 75_000 ms becomes "1:15". An hour or more becomes "1:02:03". */
    fun clock(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun minutes(ms: Long): String {
        val m = Math.round(ms / 60_000.0)
        return if (m < 1) "under a minute" else if (m == 1L) "1 minute" else "$m minutes"
    }
}
