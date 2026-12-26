package app.onepeace.walkrecorder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Lantern Trail colours, from DESIGN.md. */
object Ink {
    const val GROUND = 0xFF17131F.toInt()
    const val PANEL = 0xFF211B2D.toInt()
    const val RAISED = 0xFF3A3050.toInt()
    const val TEXT = 0xFFECE7F5.toInt()
    const val QUIET = 0xFFB9B0CC.toInt()
    const val LINE = 0xFF5B4B7A.toInt()
    const val VIOLET = 0xFFA78BFA.toInt()
    const val AMBER = 0xFFF2B544.toInt()
    const val AMBER_PALE = 0xFFFBE3A6.toInt()
    const val BLUE = 0xFF8CC8FF.toInt()
    const val UNLIT = 0xFF2E2540.toInt()
}

class Look(private val context: Context) {
    val regular: Typeface = context.resources.getFont(R.font.atkinson_regular)
    val bold: Typeface = context.resources.getFont(R.font.atkinson_bold)
    val title: Typeface = try {
        // Bricolage Grotesque is one file holding every weight. Ask for 700.
        val font = Font.Builder(context.resources, R.font.bricolage)
            .setFontVariationSettings("'wght' 700")
            .build()
        Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).build()
    } catch (e: Exception) {
        bold
    }

    fun dp(v: Int): Int = (v * context.resources.displayMetrics.density + 0.5f).toInt()
    fun dpf(v: Float): Float = v * context.resources.displayMetrics.density

    fun fill(color: Int, cornerDp: Int) = GradientDrawable().apply {
        setColor(color)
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

    fun panel(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = fill(Ink.PANEL, 16)
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    /** A flat button. Main buttons are 56dp tall, the rest 48dp. */
    fun button(label: String, main: Boolean = false): TextView = text(
        label, 16f, if (main) Ink.GROUND else Ink.TEXT, bold,
    ).apply {
        gravity = Gravity.CENTER
        background = fill(if (main) Ink.VIOLET else Ink.RAISED, 14)
        minHeight = dp(if (main) 56 else 48)
        minWidth = dp(64)
        setPadding(dp(16), 0, dp(16), 0)
        isClickable = true
        isFocusable = true
    }

    fun row(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun gap(heightDp: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
    }
}

/** A small drawn mark, so a status is never colour alone: a tick, a "!" or a dot. */
class MarkView(context: Context) : View(context) {
    enum class Kind { TICK, ALERT, DOT, RING }

    var kind: Kind = Kind.DOT
        set(value) { field = value; invalidate() }
    var color: Int = Ink.QUIET
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val u = minOf(w, h)
        paint.color = color
        when (kind) {
            Kind.TICK -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = u * 0.16f
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                path.reset()
                path.moveTo(u * 0.16f, u * 0.54f)
                path.lineTo(u * 0.40f, u * 0.78f)
                path.lineTo(u * 0.86f, u * 0.24f)
                canvas.drawPath(path, paint)
            }
            Kind.ALERT -> {
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(u * 0.41f, u * 0.10f, u * 0.59f, u * 0.62f, u * 0.09f, u * 0.09f, paint)
                canvas.drawCircle(u * 0.5f, u * 0.82f, u * 0.10f, paint)
            }
            Kind.DOT -> {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(u * 0.5f, u * 0.5f, u * 0.30f, paint)
            }
            Kind.RING -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = u * 0.12f
                canvas.drawCircle(u * 0.5f, u * 0.5f, u * 0.30f, paint)
            }
        }
    }
}

/** The lantern. Original pixel art in 4dp blocks. It is lit while recording. */
class LanternView(context: Context) : View(context) {
    var lit = false
        set(value) { if (field != value) { field = value; invalidate() } }

    private val paint = Paint()
    private val block = 4 * context.resources.displayMetrics.density

    private fun rect(c: Canvas, x: Int, y: Int, w: Int, h: Int, color: Int) {
        paint.color = color
        c.drawRect(x * block, y * block, (x + w) * block, (y + h) * block, paint)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension((12 * block).toInt(), (16 * block).toInt())
    }

    override fun onDraw(c: Canvas) {
        val frame = Ink.LINE
        val glass = if (lit) Ink.AMBER else Ink.UNLIT
        if (lit) rect(c, 0, 4, 12, 10, 0x22F2B544)        // soft glow
        rect(c, 4, 0, 4, 1, Ink.QUIET)                    // handle
        rect(c, 3, 1, 1, 2, Ink.QUIET)
        rect(c, 8, 1, 1, 2, Ink.QUIET)
        rect(c, 2, 3, 8, 2, frame)                        // cap
        rect(c, 3, 5, 6, 7, glass)                        // glass
        if (lit) rect(c, 5, 7, 2, 3, Ink.AMBER_PALE)      // flame
        rect(c, 2, 5, 1, 7, frame)                        // side bars
        rect(c, 9, 5, 1, 7, frame)
        rect(c, 2, 12, 8, 2, frame)                       // base
        rect(c, 4, 14, 4, 1, frame)
    }
}

/** Shows how loud the microphone is right now, in amber. */
class LevelView(context: Context) : View(context) {
    var level = 0f
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val r = height / 2f
        paint.color = Ink.UNLIT
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        // A square root makes quiet speech visible.
        val shown = Math.sqrt(level.coerceIn(0f, 1f).toDouble()).toFloat()
        if (shown > 0f) {
            paint.color = Ink.AMBER
            c.drawRoundRect(0f, 0f, maxOf(height.toFloat(), width * shown), height.toFloat(), r, r, paint)
        }
    }
}
