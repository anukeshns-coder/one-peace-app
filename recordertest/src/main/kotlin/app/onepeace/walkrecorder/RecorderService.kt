package app.onepeace.walkrecorder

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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/** What the screen needs to know about a recording in progress. */
object RecState {
    @Volatile var recording = false
    @Volatile var startElapsed = 0L      // SystemClock.elapsedRealtime() at the start
    @Volatile var frames = 0L
    @Volatile var level = 0f             // 0 to 1, loudest sample in the last tenth of a second
    @Volatile var fileName: String? = null
    @Volatile var lastError: String? = null
    @Volatile var changes = 0            // goes up when a recording starts or ends
}

/**
 * Records the microphone to a file while the screen is off.
 *
 * It runs as an Android "foreground service" of type microphone, which is the type made
 * for voice recorders. Android only lets it start while the app is on screen.
 * Audio is written to the file ten times a second, so closing the app loses almost nothing.
 */
class RecorderService : Service() {

    companion object {
        const val ACTION_START = "app.onepeace.walkrecorder.START"
        const val ACTION_STOP = "app.onepeace.walkrecorder.STOP"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1
        private const val MAX_MS = 2 * 60 * 60 * 1000L   // stop by itself after two hours
        private const val SAVE_EVERY_MS = 2_000L

        fun recordingsDir(context: Context): File {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            return File(base, "recordings").apply { mkdirs() }
        }

        fun batteryUnrestricted(context: Context): Boolean {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return pm.isIgnoringBatteryOptimizations(context.packageName)
        }
    }

    @Volatile private var running = false
    private var thread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                if (running) running = false else finish()
            }
            ACTION_START -> if (!running) begin()
            else -> if (!running) finish()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        RecState.lastError = null
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(System.currentTimeMillis()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: Exception) {
            // Android refused, for example because the app was not on screen
            // or the microphone permission is missing.
            RecState.lastError = "Android would not start the recorder: ${e.javaClass.simpleName}"
            RecState.changes++
            stopSelf()
            return
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "walkrecorder:recording").apply {
            setReferenceCounted(false)
            acquire(MAX_MS + 60_000)
        }

        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val wav = File(recordingsDir(this), "walk_$stamp.wav")

        running = true
        RecState.fileName = wav.name
        RecState.frames = 0
        RecState.level = 0f
        RecState.startElapsed = SystemClock.elapsedRealtime()
        RecState.recording = true
        RecState.changes++

        thread = Thread({ record(wav) }, "recorder").apply { start() }
    }

    private fun record(wav: File) {
        val metaFile = Store.metaFor(wav)
        val meta = RecordingMeta(
            startWallMs = System.currentTimeMillis(),
            batteryUnrestricted = batteryUnrestricted(this),
            appVersion = BuildConfig.VERSION_NAME,
            android = "${Build.VERSION.RELEASE} (${Build.MODEL})",
        )
        val startElapsed = RecState.startElapsed
        var recorder: AudioRecord? = null
        var raf: RandomAccessFile? = null
        var callback: AudioManager.AudioRecordingCallback? = null
        val callbackExecutor = Executors.newSingleThreadExecutor()
        var reason = "user"
        var dataBytes = 0L

        try {
            val rate = Wav.SAMPLE_RATE
            val minBuffer = AudioRecord.getMinBufferSize(
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) throw IllegalStateException("This phone refused 16 kHz mono recording")
            // A two second buffer, so a short stall in this app does not drop audio.
            val bufferBytes = maxOf(minBuffer * 4, rate * Wav.BYTES_PER_FRAME * 2)
            recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes,
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("The microphone could not be opened")
            }

            raf = RandomAccessFile(wav, "rw")
            raf.setLength(0)
            raf.write(Wav.header(0))
            meta.save(metaFile)

            // Android tells us if it silences our microphone, for example during a phone call.
            val sessionId = recorder.audioSessionId
            var wasSilenced = false
            callback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                    val silenced = configs?.any {
                        it.clientAudioSessionId == sessionId && it.isClientSilenced
                    } == true
                    if (silenced && !wasSilenced) meta.silencedEvents++
                    wasSilenced = silenced
                }
            }
            recorder.registerAudioRecordingCallback(callbackExecutor, callback)

            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("The microphone is in use by something else")
            }

            val samples = ShortArray(rate / 10)                       // a tenth of a second
            val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            var lastSave = SystemClock.elapsedRealtime()
            var errorsInARow = 0

            while (running) {
                val n = recorder.read(samples, 0, samples.size)
                val now = SystemClock.elapsedRealtime()
                if (n <= 0) {
                    meta.readErrors++
                    errorsInARow++
                    if (errorsInARow > 50) { reason = "error"; break }
                    Thread.sleep(100)
                    continue
                }
                errorsInARow = 0

                var peak = 0
                bytes.clear()
                for (i in 0 until n) {
                    val s = samples[i]
                    bytes.putShort(s)
                    val a = abs(s.toInt())
                    if (a > peak) peak = a
                }
                raf.write(bytes.array(), 0, n * 2)
                dataBytes += n * 2L

                meta.frames += n
                if (peak == 0) meta.zeroFrames += n
                meta.clockMs = now - startElapsed
                RecState.frames = meta.frames
                RecState.level = peak / 32768f

                if (now - lastSave >= SAVE_EVERY_MS) {
                    lastSave = now
                    Wav.writeSizes(raf, dataBytes)
                    raf.fd.sync()
                    meta.save(metaFile)
                }
                if (meta.clockMs >= MAX_MS) { reason = "limit"; break }
            }
        } catch (e: Exception) {
            reason = "error"
            RecState.lastError = e.message ?: e.javaClass.simpleName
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
            meta.clockMs = SystemClock.elapsedRealtime() - startElapsed
            meta.finished = true
            meta.stopReason = reason
            try { meta.save(metaFile) } catch (_: Exception) {}

            running = false
            RecState.recording = false
            RecState.fileName = null
            RecState.level = 0f
            RecState.changes++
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

    private fun buildNotification(startedAt: Long): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while a recording is running"
                setSound(null, null)
            },
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Recording")
            .setContentText("Tap to open. The recording is saved as it goes.")
            .setContentIntent(open)
            .setOngoing(true)
            .setWhen(startedAt)
            .setUsesChronometer(true)
            .setColor(0xFFA78BFA.toInt())
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "Stop and save", stop).build())
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }
}
