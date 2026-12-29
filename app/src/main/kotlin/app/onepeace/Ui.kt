package app.onepeace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Lantern Trail colours, from DESIGN.md. */
object Ink {
    const val GROUND = 0xFF17131F.toInt()
    const val PANEL = 0xFF211B2D.toInt()
    const val BAR = 0xFF1D1828.toInt()
    const val RAISED = 0xFF3A3050.toInt()
    const val TICKED = 0xFF2E2540.toInt()
    const val UNTICKED = 0xFF1B1626.toInt()
    const val TEXT = 0xFFECE7F5.toInt()
    const val QUIET = 0xFFB9B0CC.toInt()
    const val LINE = 0xFF5B4B7A.toInt()
    const val BOX_EDGE = 0xFF8B7FB0.toInt()
    const val LINK = 0xFFC4B5FD.toInt()
    const val VIOLET = 0xFFA78BFA.toInt()
    const val AMBER = 0xFFF2B544.toInt()
    const val AMBER_PALE = 0xFFFBE3A6.toInt()
    const val BLUE = 0xFF8CC8FF.toInt()
}

class Look(private val context: Context) {
    val regular: Typeface = load("fonts/atkinson_regular.ttf", Typeface.DEFAULT)
    val bold: Typeface = load("fonts/atkinson_bold.ttf", Typeface.DEFAULT_BOLD)
    val title: Typeface = try {
        // Bricolage Grotesque is one file holding every weight. Ask for 700.
        Typeface.Builder(context.assets, "fonts/bricolage.ttf").setFontVariationSettings("'wght' 700").build() ?: bold
    } catch (e: Exception) {
        bold
    }

    private fun load(path: String, fallback: Typeface): Typeface =
        try { Typeface.createFromAsset(context.assets, path) } catch (e: Exception) { fallback }

    fun dp(v: Int): Int = (v * context.resources.displayMetrics.density + 0.5f).toInt()
    fun dpf(v: Float): Float = v * context.resources.displayMetrics.density

    fun fill(color: Int, cornerDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(cornerDp.toFloat())
    }

    fun outline(color: Int, cornerDp: Int, widthDp: Float = 1.5f) = GradientDrawable().apply {
        setColor(0)
        setStroke(dpf(widthDp).toInt().coerceAtLeast(1), color)
        cornerRadius = dpf(cornerDp.toFloat())
    }

    fun text(s: String, sizeSp: Float = 16f, color: Int = Ink.TEXT, face: Typeface = regular) =
        TextView(context).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            typeface = face
            fontFeatureSettings = "tnum"       // equal-width digits
            setLineSpacing(0f, 1.15f)
        }

    fun title(s: String, sizeSp: Float = 28f) = text(s, sizeSp, Ink.TEXT, title).apply { setLineSpacing(0f, 1.0f) }

    fun column(): LinearLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun row(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun panel(): LinearLayout = column().apply {
        background = fill(Ink.PANEL, 16)
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    /** A panel's heading with a count on the right, such as "Morning habits" and "4 of 6". */
    fun heading(titleText: String, right: String? = null, rightColor: Int = Ink.QUIET): LinearLayout = row().apply {
        addView(text(titleText, 16f, Ink.TEXT, bold), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (right != null) addView(text(right, 14f, rightColor))
        setPadding(0, 0, 0, dp(10))
    }

    /** A flat button. `main` is the one violet button of a screen: 56dp tall. */
    fun button(label: String, main: Boolean = false, outlined: Boolean = false): TextView = text(
        label, 16f, if (main) Ink.GROUND else Ink.TEXT, bold,
    ).apply {
        gravity = Gravity.CENTER
        background = when {
            main -> fill(Ink.VIOLET, 14)
            outlined -> outline(Ink.BOX_EDGE, 14)
            else -> fill(Ink.RAISED, 14)
        }
        minHeight = dp(if (main) 56 else 48)
        minWidth = dp(64)
        setPadding(dp(16), dp(6), dp(16), dp(6))
        isClickable = true
        isFocusable = true
    }

    fun gap(heightDp: Int) = View(context).apply { layoutParams = LinearLayout.LayoutParams(1, dp(heightDp)) }

    fun wide(heightDp: Int? = null, topDp: Int = 0) =
        LinearLayout.LayoutParams(MATCH_PARENT, heightDp?.let { dp(it) } ?: WRAP_CONTENT).apply { topMargin = dp(topDp) }

    fun icon(kind: Icon.Kind, color: Int, sizeDp: Int = 20): Icon = Icon(context).apply {
        this.kind = kind
        this.color = color
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** A status: always an icon, a word and a colour together. */
    fun status(kind: Icon.Kind, color: Int, words: String, sizeSp: Float = 14f): LinearLayout = row().apply {
        addView(icon(kind, color, 16))
        addView(text(words, sizeSp, color, bold).apply { setPadding(dp(6), 0, 0, 0) })
    }

    /** One tick box with its name. The whole tile is the tap target. */
    fun tickTile(label: String, ticked: Boolean, onTap: () -> Unit): LinearLayout = row().apply {
        background = fill(if (ticked) Ink.TICKED else Ink.UNTICKED, 12)
        minimumHeight = dp(52)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        addView(TickBox(context).apply { on = ticked }, LinearLayout.LayoutParams(dp(26), dp(26)))
        addView(
            text(label, 15f, if (ticked) Ink.TEXT else Ink.QUIET).apply { setPadding(dp(10), 0, 0, 0) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        contentDescription = label + if (ticked) ", done" else ", not done"
        isClickable = true
        setOnClickListener { onTap() }
    }

    /** Tiles two to a row. */
    fun grid(tiles: List<View>): LinearLayout = column().apply {
        var i = 0
        while (i < tiles.size) {
            val r = row().apply { gravity = Gravity.FILL_VERTICAL }
            val pair = i + 1 < tiles.size
            // A tile on its own in the last row keeps its own height.
            r.addView(tiles[i], LinearLayout.LayoutParams(0, if (pair) MATCH_PARENT else WRAP_CONTENT, 1f))
            if (pair) {
                r.addView(tiles[i + 1], LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { leftMargin = dp(8) })
            } else {
                r.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(8) })
            }
            addView(r, wide(topDp = if (i == 0) 0 else 8))
            i += 2
        }
    }

    /** A line that opens something: words on the left, a value and an arrow on the right. */
    fun linkRow(label: String, value: String? = null, color: Int = Ink.TEXT, onTap: () -> Unit): LinearLayout = row().apply {
        minimumHeight = dp(48)
        addView(text(label, 15f, color, if (color == Ink.AMBER) bold else regular), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (value != null) addView(text(value, 14f, Ink.QUIET).apply { setPadding(0, 0, dp(6), 0) })
        addView(icon(Icon.Kind.CHEVRON, if (color == Ink.AMBER) Ink.AMBER else Ink.QUIET, 16))
        isClickable = true
        setOnClickListener { onTap() }
    }

    /** A choice chip. The chosen one is raised, edged in violet and carries a tick. */
    fun chip(label: String, chosen: Boolean, onTap: () -> Unit): LinearLayout = row().apply {
        gravity = Gravity.CENTER
        background = if (chosen) GradientDrawable().apply {
            setColor(Ink.RAISED); cornerRadius = dpf(12f); setStroke(dp(2), Ink.VIOLET)
        } else fill(Ink.UNTICKED, 12)
        minimumHeight = dp(44)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        if (chosen) addView(icon(Icon.Kind.TICK, Ink.LINK, 14).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = dp(6) })
        addView(text(label, 14f, if (chosen) Ink.TEXT else Ink.QUIET, if (chosen) bold else regular))
        contentDescription = label + if (chosen) ", chosen" else ""
        isClickable = true
        setOnClickListener { onTap() }
    }

    /** Chips that wrap onto as many lines as they need. */
    fun flow(children: List<View>): FlowLayout = FlowLayout(context, dp(8)).apply { children.forEach { addView(it) } }

    /** The top of a screen that has a back arrow. Such screens hide the bottom bar. */
    fun backHeader(titleText: String, onBack: () -> Unit): LinearLayout = row().apply {
        val back = FrameLayout(context).apply {
            addView(icon(Icon.Kind.BACK, Ink.TEXT, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            contentDescription = "Back"
            isClickable = true
            setOnClickListener { onBack() }
        }
        addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(title(titleText), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        setPadding(0, dp(4), dp(12), dp(8))
    }
}

/** A small drawn mark. Used so that no status is colour alone, and for the menu. */
class Icon(context: Context) : View(context) {
    enum class Kind { TICK, ALERT, DOT, RING, BACK, CHEVRON, PLUS, SUN, FLAG, MIC, TIMER, BARS, PAUSE, WAIT }

    var kind: Kind = Kind.DOT
        set(value) { field = value; invalidate() }
    var color: Int = Ink.QUIET
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun stroke(u: Float, w: Float = 0.12f) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = u * w
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val u = minOf(width, height).toFloat()
        canvas.translate((width - u) / 2f, (height - u) / 2f)
        paint.color = color
        path.reset()
        when (kind) {
            Kind.TICK -> {
                stroke(u, 0.16f)
                path.moveTo(u * 0.16f, u * 0.54f); path.lineTo(u * 0.40f, u * 0.78f); path.lineTo(u * 0.86f, u * 0.24f)
                canvas.drawPath(path, paint)
            }
            Kind.ALERT -> {
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(u * 0.41f, u * 0.10f, u * 0.59f, u * 0.62f, u * 0.09f, u * 0.09f, paint)
                canvas.drawCircle(u * 0.5f, u * 0.82f, u * 0.10f, paint)
            }
            Kind.DOT -> { paint.style = Paint.Style.FILL; canvas.drawCircle(u * 0.5f, u * 0.5f, u * 0.30f, paint) }
            Kind.RING -> { stroke(u); canvas.drawCircle(u * 0.5f, u * 0.5f, u * 0.30f, paint) }
            Kind.BACK -> {
                stroke(u)
                path.moveTo(u * 0.62f, u * 0.14f); path.lineTo(u * 0.26f, u * 0.5f); path.lineTo(u * 0.62f, u * 0.86f)
                canvas.drawPath(path, paint)
            }
            Kind.CHEVRON -> {
                stroke(u, 0.14f)
                path.moveTo(u * 0.36f, u * 0.16f); path.lineTo(u * 0.70f, u * 0.5f); path.lineTo(u * 0.36f, u * 0.84f)
                canvas.drawPath(path, paint)
            }
            Kind.PLUS -> {
                stroke(u, 0.14f)
                canvas.drawLine(u * 0.5f, u * 0.14f, u * 0.5f, u * 0.86f, paint)
                canvas.drawLine(u * 0.14f, u * 0.5f, u * 0.86f, u * 0.5f, paint)
            }
            Kind.SUN -> {
                stroke(u, 0.09f)
                canvas.drawCircle(u * 0.5f, u * 0.5f, u * 0.18f, paint)
                for (i in 0 until 8) {
                    val a = Math.PI * 2 * i / 8
                    val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
                    canvas.drawLine(u * (0.5f + 0.31f * c), u * (0.5f + 0.31f * s), u * (0.5f + 0.42f * c), u * (0.5f + 0.42f * s), paint)
                }
            }
            Kind.FLAG -> {
                stroke(u, 0.09f)
                canvas.drawLine(u * 0.26f, u * 0.12f, u * 0.26f, u * 0.90f, paint)
                path.moveTo(u * 0.26f, u * 0.16f); path.lineTo(u * 0.80f, u * 0.16f); path.lineTo(u * 0.66f, u * 0.34f)
                path.lineTo(u * 0.80f, u * 0.52f); path.lineTo(u * 0.26f, u * 0.52f)
                canvas.drawPath(path, paint)
            }
            Kind.MIC -> {
                stroke(u, 0.09f)
                canvas.drawRoundRect(u * 0.38f, u * 0.10f, u * 0.62f, u * 0.56f, u * 0.12f, u * 0.12f, paint)
                canvas.drawArc(RectF(u * 0.24f, u * 0.22f, u * 0.76f, u * 0.72f), 0f, 180f, false, paint)
                canvas.drawLine(u * 0.5f, u * 0.72f, u * 0.5f, u * 0.90f, paint)
            }
            Kind.TIMER -> {
                stroke(u, 0.09f)
                canvas.drawCircle(u * 0.5f, u * 0.56f, u * 0.32f, paint)
                canvas.drawLine(u * 0.5f, u * 0.56f, u * 0.5f, u * 0.36f, paint)
                canvas.drawLine(u * 0.40f, u * 0.10f, u * 0.60f, u * 0.10f, paint)
            }
            Kind.BARS -> {
                stroke(u, 0.10f)
                canvas.drawLine(u * 0.24f, u * 0.84f, u * 0.24f, u * 0.56f, paint)
                canvas.drawLine(u * 0.5f, u * 0.84f, u * 0.5f, u * 0.18f, paint)
                canvas.drawLine(u * 0.76f, u * 0.84f, u * 0.76f, u * 0.40f, paint)
            }
            Kind.PAUSE -> {
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(u * 0.26f, u * 0.18f, u * 0.42f, u * 0.82f, u * 0.05f, u * 0.05f, paint)
                canvas.drawRoundRect(u * 0.58f, u * 0.18f, u * 0.74f, u * 0.82f, u * 0.05f, u * 0.05f, paint)
            }
            Kind.WAIT -> {
                stroke(u, 0.10f)
                canvas.drawCircle(u * 0.5f, u * 0.5f, u * 0.36f, paint)
                canvas.drawLine(u * 0.5f, u * 0.5f, u * 0.5f, u * 0.28f, paint)
                canvas.drawLine(u * 0.5f, u * 0.5f, u * 0.66f, u * 0.58f, paint)
            }
        }
    }
}

/** The tick box: light blue with a dark tick when done, an empty edged box when not. */
class TickBox(context: Context) : View(context) {
    var on = false
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val r = w * 0.34f
        if (on) {
            paint.style = Paint.Style.FILL
            paint.color = Ink.BLUE
            c.drawRoundRect(0f, 0f, w, w, r, r, paint)
            paint.style = Paint.Style.STROKE
            paint.color = Ink.GROUND
            paint.strokeWidth = w * 0.13f
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            path.reset()
            path.moveTo(w * 0.24f, w * 0.52f); path.lineTo(w * 0.43f, w * 0.71f); path.lineTo(w * 0.77f, w * 0.31f)
            c.drawPath(path, paint)
        } else {
            val inset = w * 0.06f
            paint.style = Paint.Style.STROKE
            paint.color = Ink.BOX_EDGE
            paint.strokeWidth = w * 0.09f
            c.drawRoundRect(inset, inset, w - inset, w - inset, r, r, paint)
        }
    }
}

/** Lays children out left to right and wraps to a new line when the row is full. */
class FlowLayout(context: Context, private val gap: Int) : android.view.ViewGroup(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val max = MeasureSpec.getSize(widthSpec)
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + child.measuredWidth > max) { x = 0; y += rowH + gap; rowH = 0 }
            x += child.measuredWidth + gap
            rowH = maxOf(rowH, child.measuredHeight)
        }
        setMeasuredDimension(max, y + rowH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val max = r - l
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (x > 0 && x + child.measuredWidth > max) { x = 0; y += rowH + gap; rowH = 0 }
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            x += child.measuredWidth + gap
            rowH = maxOf(rowH, child.measuredHeight)
        }
    }
}

/**
 * A row of round dots to pick a point on a scale (mood or energy). The picked dot is
 * larger with a pale ring, and its word is shown above, so colour is never the only cue.
 */
class ScaleView(context: Context, private val colors: IntArray, private val onPick: (Int) -> Unit) : View(context) {
    var picked: Int = -1
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = context.resources.displayMetrics.density

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (48 * d).toInt())
    }

    private fun centre(i: Int): Float {
        val slot = width / colors.size.toFloat()
        return slot * i + slot / 2
    }

    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        for (i in colors.indices) {
            val cx = centre(i)
            if (i == picked) {
                paint.style = Paint.Style.FILL
                paint.color = Ink.TEXT
                c.drawCircle(cx, cy, 17 * d, paint)
                paint.color = Ink.GROUND
                c.drawCircle(cx, cy, 14.5f * d, paint)
                paint.color = colors[i]
                c.drawCircle(cx, cy, 12 * d, paint)
            } else {
                paint.style = Paint.Style.FILL
                paint.color = colors[i]
                c.drawCircle(cx, cy, 9 * d, paint)
            }
        }
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.action == android.view.MotionEvent.ACTION_UP) {
            val i = (e.x / (width / colors.size.toFloat())).toInt().coerceIn(0, colors.size - 1)
            onPick(i)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    companion object {
        /** Blue for low through grey for steady to orange for high. Safe for red-green colour blindness. */
        val MOOD = intArrayOf(0xFF3B82D6.toInt(), 0xFF6BA6E8.toInt(), 0xFFA9C8EC.toInt(), 0xFFB9B0CC.toInt(), 0xFFF3D9A4.toInt(), 0xFFF2B544.toInt(), 0xFFF08A24.toInt())
        val ENERGY = intArrayOf(0xFF5B4B7A.toInt(), 0xFF7A63B8.toInt(), 0xFF9278E0.toInt(), 0xFFA78BFA.toInt(), 0xFFD6C8FF.toInt())
    }
}

/** Shows how loud the microphone is right now, as a moving row of amber bars. */
class WaveView(context: Context) : View(context) {
    private val history = FloatArray(48)
    private var head = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var live = true

    fun push(level: Float) {
        // A square root makes quiet speech visible.
        history[head] = Math.sqrt(level.coerceIn(0f, 1f).toDouble()).toFloat()
        head = (head + 1) % history.size
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val slot = width / history.size.toFloat()
        val barW = slot * 0.5f
        paint.color = if (live) Ink.AMBER else Ink.LINE
        for (i in history.indices) {
            val v = history[(head + i) % history.size]
            val h = maxOf(height * 0.08f, height * v)
            val x = slot * i + (slot - barW) / 2
            c.drawRoundRect(x, (height - h) / 2, x + barW, (height + h) / 2, barW / 2, barW / 2, paint)
        }
    }
}

/**
 * The pixel scene at the top of a screen. Original art in 4dp blocks. A row of lanterns
 * along the trail shows progress: one lights each time something is done.
 */
class SceneView(context: Context) : View(context) {
    var night = false
        set(value) { field = value; invalidate() }
    var lanterns = 6
        set(value) { field = value; invalidate() }
    var lit = 0
        set(value) { field = value; invalidate() }

    private val paint = Paint()
    private val b = 4 * context.resources.displayMetrics.density

    private fun rect(c: Canvas, x: Int, y: Int, w: Int, h: Int, color: Int) {
        paint.color = color
        c.drawRect(x * b, y * b, (x + w) * b, (y + h) * b, paint)
    }

    /** Height of the near hill at column x, in blocks above the bottom. A gentle stepped ridge. */
    private fun hill(x: Int, cols: Int): Int {
        val t = x / cols.toDouble()
        return (5 + 3.2 * Math.sin(t * Math.PI * 1.3 + 0.4) + 1.2 * Math.sin(t * Math.PI * 4.1)).toInt()
    }

    override fun onDraw(c: Canvas) {
        val cols = Math.ceil(width / b.toDouble()).toInt()
        val rows = Math.ceil(height / b.toDouble()).toInt()

        if (night) {
            rect(c, 0, 0, cols, rows, 0xFF17131F.toInt())
            rect(c, 0, rows * 5 / 10, cols, rows, 0xFF1C1730.toInt())
            rect(c, 0, rows * 7 / 10, cols, rows, 0xFF221B3A.toInt())
            // Stars: kept to the right-hand side and the lower sky, away from the title.
            var seed = 7
            for (i in 0 until 26) {
                seed = (seed * 1103515245 + 12345) and 0x7fffffff
                val sx = cols * 60 / 100 + seed % (cols * 40 / 100).coerceAtLeast(1)
                seed = (seed * 1103515245 + 12345) and 0x7fffffff
                val sy = 1 + seed % (rows * 6 / 10).coerceAtLeast(1)
                rect(c, sx, sy, 1, 1, if (i % 4 == 0) 0xFFB9B0CC.toInt() else 0xFF5B4B7A.toInt())
            }
            // Moon
            val mx = cols - 13
            val my = 4
            rect(c, mx + 1, my, 5, 1, 0xFFECE7F5.toInt())
            rect(c, mx, my + 1, 7, 5, 0xFFECE7F5.toInt())
            rect(c, mx + 1, my + 6, 5, 1, 0xFFECE7F5.toInt())
            rect(c, mx + 4, my + 1, 2, 2, 0xFFB9B0CC.toInt())
            rect(c, mx + 1, my + 4, 2, 1, 0xFFB9B0CC.toInt())
        } else {
            // Sunrise sky, darkest at the top.
            val bands = intArrayOf(0xFF241B38.toInt(), 0xFF3A2850.toInt(), 0xFF5A3660.toInt(), 0xFF8A4A6C.toInt(), 0xFFB8616B.toInt(), 0xFFE08A5E.toInt())
            val skyRows = rows - 6
            val weights = intArrayOf(30, 20, 16, 14, 11, 9)
            var y = 0
            for (i in bands.indices) {
                val h = if (i == bands.size - 1) skyRows - y else skyRows * weights[i] / 100
                rect(c, 0, y, cols, h + 1, bands[i])
                y += h
            }
            // The sun, half risen.
            val sx = cols * 62 / 100
            val sy = rows - 8
            rect(c, sx + 2, sy - 4, 6, 1, 0xFFFBE3A6.toInt())
            rect(c, sx + 1, sy - 3, 8, 1, 0xFFFBE3A6.toInt())
            rect(c, sx, sy - 2, 10, 4, 0xFFF2B544.toInt())
            rect(c, sx + 1, sy - 2, 8, 2, 0xFFFBE3A6.toInt())
            // Far hills
            for (x in 0 until cols) {
                val h = (4 + 2.4 * Math.sin(x / cols.toDouble() * Math.PI * 2.2 + 2.0)).toInt()
                rect(c, x, rows - 4 - h, 1, h + 4, 0xFF4A2F55.toInt())
            }
        }

        // Near hill and ground
        val hillColor = if (night) 0xFF2A2140.toInt() else 0xFF2B2038.toInt()
        for (x in 0 until cols) {
            val h = hill(x, cols)
            rect(c, x, rows - h, 1, h, hillColor)
        }
        rect(c, 0, rows - 2, cols, 2, Ink.GROUND)

        // Lanterns along the ridge
        val n = lanterns.coerceIn(0, 12)
        if (n > 0) {
            val margin = 5
            val span = cols - margin * 2
            for (i in 0 until n) {
                val x = margin + if (n == 1) span / 2 else span * i / (n - 1)
                val ground = rows - hill(x, cols)
                val on = i < lit
                if (on) rect(c, x - 2, ground - 8, 5, 5, 0x33F2B544)             // glow
                rect(c, x, ground - 4, 1, 4, 0xFF5B4B7A.toInt())                  // post
                rect(c, x - 1, ground - 7, 3, 3, if (on) Ink.AMBER else 0xFF3A3050.toInt())
                if (on) rect(c, x, ground - 6, 1, 1, Ink.AMBER_PALE)
                rect(c, x - 1, ground - 8, 3, 1, 0xFF5B4B7A.toInt())              // cap
            }
        }
    }
}
