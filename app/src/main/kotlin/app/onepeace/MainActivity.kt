package app.onepeace

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.LocalDate

/** One screen of the app. `build` draws it afresh from what is saved; nothing else holds state. */
abstract class Screen(val act: MainActivity) {
    val look: Look get() = act.look
    val store: Store get() = App.store

    /** The bottom menu shows on the main places only. Screens with a back arrow hide it. */
    open val showBar: Boolean = false

    /** False while the person is typing, so a background save does not redraw under them. */
    open val redrawOnSync: Boolean = true

    var scroll: ScrollView? = null
    var scrollY = 0

    abstract fun build(): View
    open fun tick() {}
    open fun onLeave() {}

    /** A scrolling page with the standard 12dp side margins. */
    protected fun page(vararg parts: View?, top: View? = null): View {
        val column = look.column().apply { setPadding(look.dp(12), 0, look.dp(12), look.dp(24)) }
        for (p in parts) if (p != null) {
            if (p.layoutParams == null) column.addView(p, look.wide(topDp = 12)) else column.addView(p)
        }
        val outer = look.column()
        if (top != null) outer.addView(top)
        outer.addView(column)
        val s = ScrollView(act).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(outer, MATCH_PARENT, WRAP_CONTENT)
        }
        scroll = s
        return s
    }
}

class MainActivity : Activity() {

    lateinit var look: Look
    private lateinit var content: FrameLayout
    private lateinit var bar: LinearLayout
    private val stack = ArrayList<Screen>()
    private val handler = Handler(Looper.getMainLooper())
    private var afterPermission: ((Boolean) -> Unit)? = null
    private var afterSpeech: ((String) -> Unit)? = null
    private var tab = 0

    private val onSync: () -> Unit = { if (stack.lastOrNull()?.redrawOnSync == true) render() }
    private val ticker = object : Runnable {
        override fun run() {
            stack.lastOrNull()?.tick()
            handler.postDelayed(this, 250)
        }
    }

    val current: Screen? get() = stack.lastOrNull()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        look = Look(this)
        content = FrameLayout(this)
        bar = look.row()
        val root = look.column().apply {
            setBackgroundColor(Ink.GROUND)
            addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, look.dp(72)))
        }
        // Keep clear of the status bar, the camera hole and the bottom gesture bar.
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(root)
        stack += TodayScreen(this)
        render()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        when (intent?.getStringExtra("open")) {
            "night" -> { home(); open(NightScreen(this, App.store.today())) }
            "shot" -> openForScreenshot(intent.getStringExtra("screen") ?: "")
        }
        intent?.removeExtra("open")
        // A recording in progress always comes back to its own screen.
        Recorder.session?.let { s ->
            if (current !is NightScreen && current !is SayScreen) {
                open(if (s.kind == "night") NightScreen(this, LocalDate.parse(s.date)) else SayScreen(this, LocalDate.parse(s.date)))
            }
        }
    }

    /** Opens one screen by name. Used by the build's screenshot check. */
    private fun openForScreenshot(name: String) {
        val today = App.store.today()
        home()
        when (name) {
            "night" -> open(NightScreen(this, today))
            "check" -> open(CheckScreen(this, null, today))
            "done" -> open(DoneScreen(this, today))
            "catchup" -> open(CatchUpScreen(this))
            "habits" -> open(HabitsScreen(this))
            "settings" -> open(SettingsScreen(this))
            "past" -> open(TodayScreen(this, today.minusDays(1)))
        }
    }

    override fun onResume() {
        super.onResume()
        Sync.listen(onSync)
        Sync.kick(pull = true)
        Nudge.schedule(this)
        handler.post(ticker)
        render()
    }

    override fun onPause() {
        super.onPause()
        Sync.unlisten(onSync)
        handler.removeCallbacks(ticker)
    }

    // ---------- Moving between screens ----------

    fun open(screen: Screen) { stack.lastOrNull()?.onLeave(); stack += screen; render() }

    fun replace(screen: Screen) {
        stack.lastOrNull()?.onLeave()
        if (stack.size > 1) stack.removeAt(stack.size - 1)
        stack += screen
        render()
    }

    fun back() {
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1).onLeave()
            render()
        } else if (tab != 0) {
            home()
        } else {
            finish()
        }
    }

    /** Back to the Today screen. */
    fun home() {
        stack.forEach { it.onLeave() }
        stack.clear()
        tab = 0
        stack += TodayScreen(this)
        render()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    fun render() {
        val screen = stack.lastOrNull() ?: return
        screen.scroll?.let { screen.scrollY = it.scrollY }
        content.removeAllViews()
        content.addView(screen.build(), MATCH_PARENT, MATCH_PARENT)
        screen.scroll?.let { s -> s.post { s.scrollTo(0, screen.scrollY) } }
        bar.visibility = if (screen.showBar) View.VISIBLE else View.GONE
        if (screen.showBar) buildBar()
    }

    private fun buildBar() {
        bar.removeAllViews()
        bar.setBackgroundColor(Ink.BAR)
        val items = listOf(
            Triple("Today", Icon.Kind.SUN, 0), Triple("Quests", Icon.Kind.FLAG, 1), Triple("Talk", Icon.Kind.MIC, 2),
            Triple("Focus", Icon.Kind.TIMER, 3), Triple("Progress", Icon.Kind.BARS, 4),
        )
        for ((label, kind, index) in items) {
            val on = tab == index
            val cell = look.column().apply {
                gravity = Gravity.CENTER
                isClickable = true
                contentDescription = label
                setOnClickListener { pickTab(index, label) }
            }
            if (index == 2) {
                // Talk is the round violet button in the middle.
                val round = FrameLayout(this).apply {
                    background = look.fill(Ink.VIOLET, 26)
                    addView(look.icon(kind, Ink.GROUND, 24), FrameLayout.LayoutParams(look.dp(24), look.dp(24), Gravity.CENTER))
                }
                cell.addView(round, LinearLayout.LayoutParams(look.dp(52), look.dp(52)))
            } else {
                cell.addView(look.icon(kind, if (on) Ink.TEXT else Ink.QUIET, 22))
                cell.addView(look.text(label, 13f, if (on) Ink.TEXT else Ink.QUIET, if (on) look.bold else look.regular).apply {
                    setPadding(0, look.dp(4), 0, 0)
                    gravity = Gravity.CENTER
                    maxLines = 1
                })
            }
            bar.addView(cell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }
    }

    private fun pickTab(index: Int, label: String) {
        if (index == 0) { home(); return }
        stack.forEach { it.onLeave() }
        stack.clear()
        tab = index
        stack += SoonScreen(this, label)
        render()
    }

    // ---------- Asking Android for things ----------

    fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Asks for the microphone (and, once, for notifications), then calls back with whether recording can start. */
    fun withMicrophone(then: (Boolean) -> Unit) {
        val need = ArrayList<String>()
        if (!granted(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS) && !App.store.askedNotifications) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isEmpty()) { then(true); return }
        afterPermission = then
        App.store.askedNotifications = true
        requestPermissions(need.toTypedArray(), 1)
    }

    fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            App.store.askedNotifications = true
            afterPermission = { render() }
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val then = afterPermission
        afterPermission = null
        then?.invoke(granted(Manifest.permission.RECORD_AUDIO))
    }

    /** Opens the phone's own speak-to-type box, for short things like a habit's name. */
    fun speak(prompt: String, then: (String) -> Unit): Boolean {
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "en-AU")
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, prompt)
        return try {
            afterSpeech = then
            startActivityForResult(intent, 3)
            true
        } catch (e: Exception) {
            afterSpeech = null
            false
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 3) {
            val words = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            val then = afterSpeech
            afterSpeech = null
            if (resultCode == RESULT_OK && !words.isNullOrBlank()) then?.invoke(words)
        }
    }
}
