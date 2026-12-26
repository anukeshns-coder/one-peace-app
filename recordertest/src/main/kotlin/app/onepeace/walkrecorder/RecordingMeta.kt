package app.onepeace.walkrecorder

import java.io.File
import java.util.Properties

enum class Verdict { WHOLE, GAPS, SILENT, EMPTY }

/** The facts about one recording, kept in a small text file beside the audio.
 *  It is saved every two seconds while recording, so it survives a force-close. */
data class RecordingMeta(
    var startWallMs: Long = 0,        // when it started, by the phone's clock
    var clockMs: Long = 0,            // how long the recorder ran, by the phone's uptime clock
    var frames: Long = 0,             // samples of audio actually saved
    var zeroFrames: Long = 0,         // samples that were pure digital silence (mic blocked by the system)
    var silencedEvents: Int = 0,      // times Android reported it had silenced the mic
    var readErrors: Int = 0,
    var finished: Boolean = false,
    var recovered: Boolean = false,   // true if the app was closed mid-recording and the file was repaired
    var stopReason: String = "",      // user, limit, error, closed
    var batteryUnrestricted: Boolean = false,
    var appVersion: String = "",
    var android: String = "",
) {
    val audioMs: Long get() = Wav.framesToMs(frames)
    val zeroMs: Long get() = Wav.framesToMs(zeroFrames)
    val missingMs: Long get() = (clockMs - audioMs).coerceAtLeast(0)

    /** Small differences are normal: the audio clock and the phone clock drift a little. */
    private val tolerance: Long get() = maxOf(2_000L, clockMs / 200)

    val verdict: Verdict
        get() = when {
            frames == 0L -> Verdict.EMPTY
            missingMs > tolerance -> Verdict.GAPS
            zeroMs > tolerance -> Verdict.SILENT
            else -> Verdict.WHOLE
        }

    fun save(file: File) {
        val p = Properties()
        p["startWallMs"] = startWallMs.toString()
        p["clockMs"] = clockMs.toString()
        p["frames"] = frames.toString()
        p["zeroFrames"] = zeroFrames.toString()
        p["silencedEvents"] = silencedEvents.toString()
        p["readErrors"] = readErrors.toString()
        p["finished"] = finished.toString()
        p["recovered"] = recovered.toString()
        p["stopReason"] = stopReason
        p["batteryUnrestricted"] = batteryUnrestricted.toString()
        p["appVersion"] = appVersion
        p["android"] = android
        // Write to a spare file, then swap it in, so a kill mid-write cannot leave half a file.
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { p.store(it, null) }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        fun load(file: File): RecordingMeta? = try {
            val p = Properties()
            file.inputStream().use { p.load(it) }
            RecordingMeta(
                startWallMs = p.getProperty("startWallMs", "0").toLong(),
                clockMs = p.getProperty("clockMs", "0").toLong(),
                frames = p.getProperty("frames", "0").toLong(),
                zeroFrames = p.getProperty("zeroFrames", "0").toLong(),
                silencedEvents = p.getProperty("silencedEvents", "0").toInt(),
                readErrors = p.getProperty("readErrors", "0").toInt(),
                finished = p.getProperty("finished", "false").toBoolean(),
                recovered = p.getProperty("recovered", "false").toBoolean(),
                stopReason = p.getProperty("stopReason", ""),
                batteryUnrestricted = p.getProperty("batteryUnrestricted", "false").toBoolean(),
                appVersion = p.getProperty("appVersion", ""),
                android = p.getProperty("android", ""),
            )
        } catch (e: Exception) {
            null
        }
    }
}

/** One recording on the phone: the audio file and its facts. */
data class Recording(val wav: File, val metaFile: File, val meta: RecordingMeta)

object Store {
    fun metaFor(wav: File) = File(wav.parentFile, wav.nameWithoutExtension + ".txt")

    /** Newest first. Any recording that was cut off (app force-closed, phone restarted)
     *  is repaired here, unless it is the one being recorded right now. */
    fun list(dir: File, liveFileName: String?): List<Recording> {
        val wavs = dir.listFiles { f -> f.name.endsWith(".wav") }?.sortedByDescending { it.name } ?: emptyList()
        return wavs.map { wav ->
            val metaFile = metaFor(wav)
            val meta = RecordingMeta.load(metaFile) ?: RecordingMeta(finished = false)
            if (!meta.finished && wav.name != liveFileName) {
                meta.frames = Wav.repair(wav)
                meta.finished = true
                meta.recovered = true
                meta.stopReason = "closed"
                if (meta.startWallMs == 0L) meta.startWallMs = wav.lastModified() - meta.audioMs
                try { meta.save(metaFile) } catch (_: Exception) {}
            }
            Recording(wav, metaFile, meta)
        }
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
}
