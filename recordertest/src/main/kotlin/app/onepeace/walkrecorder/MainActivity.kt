package app.onepeace.walkrecorder

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The only screen: record, see whether the recording is whole, and play it back. */
class MainActivity : Activity() {

    private lateinit var look: Look
    private val handler = Handler(Looper.getMainLooper())
    private var seenChanges = -1

    // Top of the screen
    private lateinit var lantern: LanternView
    private lateinit var stateMark: MarkView
    private lateinit var stateWord: TextView
    private lateinit var timer: TextView
    private lateinit var level: LevelView
    private lateinit var hint: TextView
    private lateinit var mainButton: TextView
    private lateinit var problem: TextView

    private lateinit var checks: LinearLayout
    private lateinit var list: LinearLayout

    // Playback: one recording at a time
    private var player: MediaPlayer? = null
    private var playingName: String? = null
    private var speed = 1f
    private var playButton: TextView? = null
    private var seekBar: SeekBar? = null
    private var position: TextView? = null
    private var dragging = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        look = Look(this)
        setContentView(buildScreen())
    }

    // ---------- Building the screen ----------

    private fun buildScreen(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(look.dp(12), look.dp(12), look.dp(12), look.dp(24))
        }

        // Title with the lantern
        val head = look.row()
        lantern = LanternView(this)
        head.addView(lantern)
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(look.dp(14), 0, 0, 0)
        }
        titles.addView(look.text("Walk recorder", 28f, Ink.TEXT, look.title))
        titles.addView(look.text("Test build. It only records.", 14f, Ink.QUIET))
        head.addView(titles)
        column.addView(head)
        column.addView(look.gap(14))

        // Recorder panel
        val rec = look.panel()
        val stateRow = look.row()
        stateMark = MarkView(this)
        stateRow.addView(stateMark, LinearLayout.LayoutParams(look.dp(20), look.dp(20)))
        stateWord = look.text("Ready", 16f, Ink.QUIET, look.bold).apply { setPadding(look.dp(8), 0, 0, 0) }
        stateRow.addView(stateWord)
        rec.addView(stateRow)
        timer = look.text("0:00", 48f, Ink.TEXT, look.bold)
        rec.addView(timer)
        level = LevelView(this)
        rec.addView(level, LinearLayout.LayoutParams(MATCH_PARENT, look.dp(8)).apply { topMargin = look.dp(4) })
        hint = look.text("", 14f, Ink.QUIET).apply { setPadding(0, look.dp(10), 0, 0) }
        rec.addView(hint)
        problem = look.text("", 14f, Ink.AMBER).apply {
            setPadding(0, look.dp(8), 0, 0)
            visibility = View.GONE
        }
        rec.addView(problem)
        rec.addView(look.gap(14))
        mainButton = look.button("Start recording", main = true)
        mainButton.setOnClickListener { onMainButton() }
        rec.addView(mainButton, LinearLayout.LayoutParams(MATCH_PARENT, look.dp(56)))
        column.addView(rec)
        column.addView(look.gap(12))

        // Checks panel
        checks = look.panel()
        column.addView(checks)
        column.addView(look.gap(18))

        // Recordings
        column.addView(look.text("Recordings", 24f, Ink.TEXT, look.title))
        column.addView(look.gap(10))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list)

        column.addView(look.gap(16))
        column.addView(
            look.text(
                "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})\n" +
                    "Android ${Build.VERSION.RELEASE}, ${Build.MODEL}",
                13f, Ink.QUIET,
            ),
        )

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Ink.GROUND)
            isFillViewport = true
            addView(column, MATCH_PARENT, WRAP_CONTENT)
        }
        // Keep clear of the status bar, the camera hole and the bottom gesture bar.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                )
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
                )
            }
            insets
        }
        return scroll
    }

    private fun buildChecks() {
        checks.removeAllViews()
        checks.addView(look.text("Phone settings", 16f, Ink.TEXT, look.bold))

        val mic = granted(Manifest.permission.RECORD_AUDIO)
        checks.addView(
            checkLine(
                mic,
                if (mic) "Microphone: allowed" else "Microphone: not allowed yet. The app asks when you start.",
            ),
        )

        val notes = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
        checks.addView(
            checkLine(
                notes,
                if (notes) "Notifications: allowed" else "Notifications: off. Recording still works, but you will not see the Recording notice.",
            ),
        )

        val unrestricted = RecorderService.batteryUnrestricted(this)
        checks.addView(
            checkLine(
                unrestricted,
                if (unrestricted) "Battery: Unrestricted" else "Battery: phone default. Test with this first.",
                neutralWhenOff = true,
            ),
        )

        val open = look.button("Open this app's phone settings")
        open.setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            )
        }
        checks.addView(
            open,
            LinearLayout.LayoutParams(MATCH_PARENT, look.dp(48)).apply { topMargin = look.dp(12) },
        )
    }

    private fun checkLine(ok: Boolean, words: String, neutralWhenOff: Boolean = false): View {
        val row = look.row().apply { setPadding(0, look.dp(10), 0, 0) }
        val mark = MarkView(this).apply {
            kind = when {
                ok -> MarkView.Kind.TICK
                neutralWhenOff -> MarkView.Kind.RING
                else -> MarkView.Kind.ALERT
            }
            color = when {
                ok -> Ink.BLUE
                neutralWhenOff -> Ink.QUIET
                else -> Ink.AMBER
            }
        }
        row.addView(mark, LinearLayout.LayoutParams(look.dp(18), look.dp(18)))
        row.addView(
            look.text(words, 15f, Ink.TEXT).apply { setPadding(look.dp(10), 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        return row
    }

    private fun buildList() {
        playButton = null
        seekBar = null
        position = null
        list.removeAllViews()

        val all = Store.list(RecorderService.recordingsDir(this), RecState.fileName)
            .filter { it.meta.finished }
        if (all.isEmpty()) {
            list.addView(look.text("None yet. Your recordings show here, newest first.", 15f, Ink.QUIET))
            return
        }
        for (r in all) {
            list.addView(recordingPanel(r))
            list.addView(look.gap(10))
        }
    }

    private fun recordingPanel(r: Recording): View {
        val m = r.meta
        val p = look.panel()
        val whenText = SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(m.startWallMs))
        p.addView(look.text(whenText, 16f, Ink.TEXT, look.bold))
        p.addView(look.text("Length ${Fmt.clock(m.audioMs)}", 24f, Ink.TEXT, look.bold))

        // The verdict: a mark, a word and a colour together.
        val verdictRow = look.row().apply { setPadding(0, look.dp(6), 0, 0) }
        val whole = m.verdict == Verdict.WHOLE
        val mark = MarkView(this).apply {
            kind = if (whole) MarkView.Kind.TICK else MarkView.Kind.ALERT
            color = if (whole) Ink.BLUE else Ink.AMBER
        }
        verdictRow.addView(mark, LinearLayout.LayoutParams(look.dp(20), look.dp(20)))
        val verdictWords = when (m.verdict) {
            Verdict.WHOLE -> if (m.recovered) "Whole, up to when the app was closed" else "Whole: nothing missing"
            Verdict.GAPS -> "Gaps: ${Fmt.clock(m.missingMs)} of audio is missing"
            Verdict.SILENT -> "Silent parts: the phone blocked the microphone for ${Fmt.clock(m.zeroMs)}"
            Verdict.EMPTY -> "Empty: no audio was saved"
        }
        verdictRow.addView(
            look.text(verdictWords, 16f, if (whole) Ink.BLUE else Ink.AMBER, look.bold)
                .apply { setPadding(look.dp(8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        p.addView(verdictRow)

        val ended = when (m.stopReason) {
            "user" -> "You stopped it."
            "limit" -> "It stopped at the two hour limit."
            "closed" -> "The app was closed while recording. The file was repaired. The last few seconds may be missing."
            "error" -> "It stopped because of an error."
            else -> ""
        }
        val details = buildString {
            append("Recorder ran ${Fmt.clock(m.clockMs)}. ")
            append("Missing ${Fmt.clock(m.missingMs)}. ")
            append("Blocked ${Fmt.clock(m.zeroMs)}.\n")
            append(ended)
            append("\nBattery setting: ${if (m.batteryUnrestricted) "Unrestricted" else "phone default"}. ")
            append("Version ${m.appVersion}.")
            if (m.silencedEvents > 0) append("\nAndroid silenced the microphone ${m.silencedEvents} time(s).")
            if (m.readErrors > 0) append("\nMicrophone read errors: ${m.readErrors}.")
        }
        p.addView(look.text(details, 13f, Ink.QUIET).apply { setPadding(0, look.dp(8), 0, 0) })

        if (m.frames == 0L) {
            p.addView(deleteButton(r), LinearLayout.LayoutParams(WRAP_CONTENT, look.dp(48)).apply { topMargin = look.dp(10) })
            return p
        }

        // Playback
        val seek = SeekBar(this).apply {
            max = m.audioMs.toInt().coerceAtLeast(1)
            progressTintList = ColorStateList.valueOf(Ink.VIOLET)
            thumbTintList = ColorStateList.valueOf(Ink.VIOLET)
            progressBackgroundTintList = ColorStateList.valueOf(Ink.LINE)
            setPadding(look.dp(10), look.dp(14), look.dp(10), look.dp(14))
        }
        p.addView(seek, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = look.dp(6) })
        val pos = look.text("0:00 of ${Fmt.clock(m.audioMs)}", 14f, Ink.QUIET)
        p.addView(pos)

        val buttons = look.row().apply { setPadding(0, look.dp(10), 0, 0) }
        val play = look.button("Play")
        val fast = look.button(if (speed == 1f) "Speed 1x" else "Speed 2x")
        buttons.addView(play, LinearLayout.LayoutParams(0, look.dp(48), 1f))
        buttons.addView(fast, LinearLayout.LayoutParams(0, look.dp(48), 1f).apply { marginStart = look.dp(8) })
        buttons.addView(deleteButton(r), LinearLayout.LayoutParams(0, look.dp(48), 1f).apply { marginStart = look.dp(8) })
        p.addView(buttons)

        val isThis = { playingName == r.wav.name }
        if (isThis()) {
            playButton = play
            seekBar = seek
            position = pos
            play.text = if (player?.isPlaying == true) "Pause" else "Play"
        }

        play.setOnClickListener {
            if (isThis() && player != null) {
                val mp = player!!
                if (mp.isPlaying) { mp.pause(); play.text = "Play" } else { startPlayer(mp); play.text = "Pause" }
            } else {
                stopPlayback()
                try {
                    val mp = MediaPlayer()
                    mp.setDataSource(r.wav.absolutePath)
                    mp.prepare()
                    mp.seekTo(seek.progress)
                    mp.setOnCompletionListener {
                        playButton?.text = "Play"
                        seekBar?.progress = seekBar?.max ?: 0
                    }
                    player = mp
                    playingName = r.wav.name
                    playButton = play
                    seekBar = seek
                    position = pos
                    startPlayer(mp)
                    play.text = "Pause"
                } catch (e: Exception) {
                    pos.text = "This file would not play: ${e.javaClass.simpleName}"
                    pos.setTextColor(Ink.AMBER)
                }
            }
        }
        fast.setOnClickListener {
            speed = if (speed == 1f) 2f else 1f
            player?.let { if (it.isPlaying) startPlayer(it) }
            buildListKeepingPlayback()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                pos.text = "${Fmt.clock(value.toLong())} of ${Fmt.clock(m.audioMs)}"
            }
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                if (isThis()) player?.seekTo(bar.progress)
            }
        })
        if (isThis()) player?.let { seek.progress = it.currentPosition }
        return p
    }

    private fun deleteButton(r: Recording): TextView {
        val b = look.button("Delete")
        b.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Delete this recording?")
                .setMessage("It cannot be brought back.")
                .setPositiveButton("Delete") { _, _ ->
                    if (playingName == r.wav.name) stopPlayback()
                    r.wav.delete()
                    r.metaFile.delete()
                    buildListKeepingPlayback()
                }
                .setNegativeButton("Keep", null)
                .show()
        }
        return b
    }

    private fun buildListKeepingPlayback() = buildList()

    // ---------- Playback ----------

    private fun startPlayer(mp: MediaPlayer) {
        mp.start()
        // Setting the speed must come after start, or Android starts playback by itself.
        try { mp.playbackParams = mp.playbackParams.setSpeed(speed) } catch (_: Exception) {}
    }

    private fun stopPlayback() {
        try { player?.release() } catch (_: Exception) {}
        player = null
        playingName = null
        playButton?.text = "Play"
        playButton = null
        seekBar = null
        position = null
    }

    // ---------- Recording ----------

    private fun granted(permission: String) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun onMainButton() {
        if (RecState.recording) {
            startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
            return
        }
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            val ask = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
                ask += Manifest.permission.POST_NOTIFICATIONS
            }
            requestPermissions(ask.toTypedArray(), 1)
            return
        }
        startRecording()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        buildChecks()
        if (granted(Manifest.permission.RECORD_AUDIO)) {
            startRecording()
        } else {
            showProblem("The app needs the microphone. Tap the settings button below, then Permissions, then Microphone, then Allow only while using the app.")
        }
    }

    private fun startRecording() {
        stopPlayback()
        buildList()
        val free = RecorderService.recordingsDir(this).usableSpace
        if (free < 300L * 1024 * 1024) {
            showProblem("The phone is nearly full. Free up some space, then try again.")
            return
        }
        showProblem(null)
        startForegroundService(
            Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_START),
        )
    }

    private fun showProblem(words: String?) {
        problem.text = words ?: ""
        problem.visibility = if (words == null) View.GONE else View.VISIBLE
    }

    // ---------- Keeping the screen up to date ----------

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 200)
        }
    }

    private fun refresh() {
        val recording = RecState.recording
        lantern.lit = recording
        if (recording) {
            stateMark.kind = MarkView.Kind.DOT
            stateMark.color = Ink.AMBER
            stateWord.text = "Recording"
            stateWord.setTextColor(Ink.AMBER)
            timer.text = Fmt.clock(SystemClock.elapsedRealtime() - RecState.startElapsed)
            level.level = RecState.level
            hint.text = "You can turn the screen off and pocket the phone. It is saved as it goes."
            mainButton.text = "Stop and save"
        } else {
            stateMark.kind = MarkView.Kind.RING
            stateMark.color = Ink.QUIET
            stateWord.text = "Ready"
            stateWord.setTextColor(Ink.QUIET)
            timer.text = "0:00"
            level.level = 0f
            hint.text = "Tap Start, then turn the screen off and pocket the phone."
            mainButton.text = "Start recording"
        }
        RecState.lastError?.let { showProblem("Something went wrong: $it") }

        if (RecState.changes != seenChanges) {
            seenChanges = RecState.changes
            buildChecks()
            buildList()
        }

        val mp = player
        if (mp != null && !dragging) {
            try {
                if (mp.isPlaying) seekBar?.progress = mp.currentPosition
            } catch (_: Exception) {}
        }
    }

    override fun onResume() {
        super.onResume()
        seenChanges = -1          // settings may have changed while we were away
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
        player?.let { if (it.isPlaying) it.pause() }
        playButton?.text = "Play"
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }
}
