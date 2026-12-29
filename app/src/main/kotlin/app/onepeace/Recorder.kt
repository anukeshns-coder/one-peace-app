package app.onepeace

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.abs

/** Plain 16-bit mono WAV at 16 kHz. The sizes in the header are rewritten as the file grows,
 *  and can be rebuilt from the file length if the app was closed mid-recording. */
object Wav {
    const val HEADER_BYTES = 44
    const val SAMPLE_RATE = 16_000

    fun header(dataBytes: Long): ByteArray {
        val b = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt((36 + dataBytes).toInt())
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(1)                       // PCM
        b.putShort(1)                       // mono
        b.putInt(SAMPLE_RATE)
        b.putInt(SAMPLE_RATE * 2)           // bytes per second
        b.putShort(2)                       // block align
        b.putShort(16)                      // bits per sample
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataBytes.toInt())
        return b.array()
    }

    /** Rewrites the two size fields. Leaves the file position at the end. */
    fun writeSizes(raf: RandomAccessFile, dataBytes: Long) {
        val four = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        raf.seek(4)
        raf.write(four.putInt(0, (36 + dataBytes).toInt()).array())
        raf.seek(40)
        raf.write(four.putInt(0, dataBytes.toInt()).array())
        raf.seek(HEADER_BYTES + dataBytes)
    }

    /** Makes a file that was cut off playable again. Returns the frames of audio in it. */
    fun repair(file: File): Long {
        if (!file.exists() || file.length() < HEADER_BYTES) return 0
        RandomAccessFile(file, "rw").use { raf ->
            var dataBytes = raf.length() - HEADER_BYTES
            if (dataBytes % 2 != 0L) {
                dataBytes -= 1
                raf.setLength(HEADER_BYTES + dataBytes)
            }
            raf.seek(0)
            raf.write(header(dataBytes))
            return dataBytes / 2
        }
    }

    /** A stretch of a recording as a small WAV file of its own, ready to send. */
    fun slice(file: File, startFrame: Long, endFrame: Long): ByteArray {
        val total = ((file.length() - HEADER_BYTES) / 2).coerceAtLeast(0)
        val from = startFrame.coerceIn(0, total)
        val to = endFrame.coerceIn(from, total)
        val dataBytes = ((to - from) * 2).toInt()
        val out = ByteArray(HEADER_BYTES + dataBytes)
        System.arraycopy(header(dataBytes.toLong()), 0, out, 0, HEADER_BYTES)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(HEADER_BYTES + from * 2)
            raf.readFully(out, HEADER_BYTES, dataBytes)
        }
        return out
    }
}

/** What the screen needs to know about a recording in progress. */
object Recorder {
    @Volatile var session: Session? = null     // the one being recorded now
    @Volatile var paused = false
    @Volatile var level = 0f                   // 0 to 1, loudest sample in the last tenth of a second
    @Volatile var lastError: String? = null
    @Volatile var changes = 0                  // goes up when a recording starts or ends

    val recording: Boolean get() = session != null

    fun start(context: Context, session: Session) {
        App.store.saveSession(session)
        val i = Intent(context, RecorderService::class.java).setAction(RecorderService.ACTION_START).putExtra("id", session.id)
        context.startForegroundService(i)
    }

    fun stop(context: Context) {
        context.startService(Intent(context, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
    }

    /** Moves to the next question: notes where in the audio the new section starts. */
    fun mark() {
        val s = session ?: return
        synchronized(s) { if (s.marks.size < QUESTIONS.size) s.marks += s.frames }
    }

    /** Any recording that was cut off (app force-closed, phone restarted) is repaired here. */
    fun repairCutOff(store: Store) {
        for (s in store.sessions()) {
            if (s.state == "RECORDING" && s.id != session?.id) {
                s.frames = Wav.repair(store.audioFile(s.id))
                s.recovered = true
                s.stopReason = "closed"
                s.state = if (s.frames > 0) "RECORDED" else "SAVED".also { s.transcriptSent = true; s.savedAtMs = System.currentTimeMillis() }
                store.saveSession(s)
            }
        }
    }

    fun batteryUnrestricted(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }
}

/**
 * Records the microphone to a file while the screen is off.
 *
 * It runs as an Android "foreground service" of type microphone, which is the type made
 * for voice recorders. Android only lets it start while the app is on screen.
 * Audio is written to the file ten times a second, and the file's header and the
 * recording's facts are saved every two seconds, so closing the app loses almost nothing.
 */
class RecorderService : Service() {

    companion object {
        const val ACTION_START = "app.onepeace.START"
        const val ACTION_STOP = "app.onepeace.STOP"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1
        private const val MAX_MS = 2 * 60 * 60 * 1000L   // stop by itself after two hours
        private const val SAVE_EVERY_MS = 2_000L
    }

    @Volatile private var running = false
    private var thread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> if (running) running = false else finish()
            ACTION_START -> if (!running) begin(intent.getStringExtra("id")) else Unit
            else -> if (!running) finish()
        }
        return START_NOT_STICKY
    }

    private fun begin(id: String?) {
        Recorder.lastError = null
        try {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Android refused, for example because the app was not on screen
            // or the microphone permission is missing.
            Recorder.lastError = "Android would not start the recorder (${e.javaClass.simpleName})."
            Recorder.changes++
            stopSelf()
            return
        }
        val session = id?.let { App.store.session(it) }
        if (session == null) { finish(); return }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "onepeace:recording").apply {
            setReferenceCounted(false)
            acquire(MAX_MS + 60_000)
        }
        running = true
        Recorder.paused = false
        Recorder.level = 0f
        Recorder.session = session
        Recorder.changes++
        thread = Thread({ record(session) }, "recorder").apply { start() }
    }

    private fun record(s: Session) {
        val store = App.store
        val wav = store.audioFile(s.id)
        var recorder: AudioRecord? = null
        var raf: RandomAccessFile? = null
        var callback: AudioManager.AudioRecordingCallback? = null
        val callbackExecutor = Executors.newSingleThreadExecutor()
        var reason = "user"
        var dataBytes = 0L
        var ranMs = 0L                     // time recording, not counting pauses
        var lastTick = SystemClock.elapsedRealtime()

        try {
            val rate = Wav.SAMPLE_RATE
            val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuffer <= 0) throw IllegalStateException("This phone refused 16 kHz mono recording")
            // A two second buffer, so a short stall in this app does not drop audio.
            val bufferBytes = maxOf(minBuffer * 4, rate * 2 * 2)
            recorder = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("The microphone could not be opened")

            raf = RandomAccessFile(wav, "rw")
            raf.setLength(0)
            raf.write(Wav.header(0))
            synchronized(s) {
                s.startWallMs = System.currentTimeMillis()
                if (s.marks.isEmpty()) s.marks += 0L
                store.saveSession(s)
            }

            // Android tells us if it silences our microphone, for example during a phone call.
            val sessionId = recorder.audioSessionId
            var wasSilenced = false
            callback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                    val silenced = configs?.any { it.clientAudioSessionId == sessionId && it.isClientSilenced } == true
                    if (silenced && !wasSilenced) s.silencedEvents++
                    wasSilenced = silenced
                }
            }
            recorder.registerAudioRecordingCallback(callbackExecutor, callback)

            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IllegalStateException("The microphone is in use by something else")

            val samples = ShortArray(rate / 10)                       // a tenth of a second
            val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            var lastSave = SystemClock.elapsedRealtime()
            var errorsInARow = 0
            lastTick = SystemClock.elapsedRealtime()

            while (running) {
                val n = recorder.read(samples, 0, samples.size)
                val now = SystemClock.elapsedRealtime()
                val step = now - lastTick
                lastTick = now
                if (n <= 0) {
                    s.readErrors++
                    errorsInARow++
                    if (errorsInARow > 50) { reason = "error"; break }
                    Thread.sleep(100)
                    continue
                }
                errorsInARow = 0
                if (Recorder.paused) {              // keep reading so the buffer stays empty, but save nothing
                    Recorder.level = 0f
                    continue
                }
                ranMs += step

                var peak = 0
                bytes.clear()
                for (i in 0 until n) {
                    val v = samples[i]
                    bytes.putShort(v)
                    val a = abs(v.toInt())
                    if (a > peak) peak = a
                }
                raf.write(bytes.array(), 0, n * 2)
                dataBytes += n * 2L

                synchronized(s) {
                    s.frames += n
                    if (peak == 0) s.zeroFrames += n
                    s.clockMs = ranMs
                }
                Recorder.level = peak / 32768f

                if (now - lastSave >= SAVE_EVERY_MS) {
                    lastSave = now
                    Wav.writeSizes(raf, dataBytes)
                    raf.fd.sync()
                    synchronized(s) { store.saveSession(s) }
                }
                if (ranMs >= MAX_MS) { reason = "limit"; break }
            }
        } catch (e: Exception) {
            reason = "error"
            Recorder.lastError = e.message ?: e.javaClass.simpleName
        } finally {
            try { callback?.let { recorder?.unregisterAudioRecordingCallback(it) } } catch (_: Exception) {}
            callbackExecutor.shutdown()
            try { recorder?.stop() } catch (_: Exception) {}
            try { recorder?.release() } catch (_: Exception) {}
            try {
                raf?.let {
                    Wav.writeSizes(it, dataBytes)
                    it.fd.sync()
                    it.close()
                }
            } catch (_: Exception) {}
            synchronized(s) {
                s.clockMs = ranMs
                s.stopReason = reason
                if (s.frames > 0) {
                    s.state = "RECORDED"
                } else {
                    // Nothing was captured. Keep the facts so the screen can say so, but there is nothing to send.
                    s.state = "SAVED"; s.transcriptSent = true; s.savedAtMs = System.currentTimeMillis()
                    s.problem = Recorder.lastError ?: "Nothing was recorded."
                }
                try { store.saveSession(s) } catch (_: Exception) {}
            }
            running = false
            Recorder.session = null
            Recorder.level = 0f
            Recorder.paused = false
            Recorder.changes++
            Sync.kick(0)
            main.post { finish() }
        }
    }

    private fun finish() {
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Swiping the app away from the recents screen must not end a recording. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        // Nothing to do: the service carries on.
    }

    override fun onDestroy() {
        running = false
        try { thread?.join(3_000) } catch (_: InterruptedException) {}
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while a recording is running"
                setSound(null, null)
            },
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecorderService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Recording your journal")
            .setContentText("Tap to open. It is saved as it goes.")
            .setContentIntent(open)
            .setOngoing(true)
            .setWhen(System.currentTimeMillis())
            .setUsesChronometer(true)
            .setColor(0xFFA78BFA.toInt())
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "Stop and save", stop).build())
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }
}
