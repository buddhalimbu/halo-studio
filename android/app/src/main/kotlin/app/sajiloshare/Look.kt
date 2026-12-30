package app.sajiloshare

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

/** Colours, small building blocks and drawn symbols: the whole look without an interface library. */
object Look {
    val bg = 0xFF0E1014.toInt(); val card = 0xFF1E222A.toInt(); val panel = 0xFF15181E.toInt(); val line = 0xFF343A45.toInt()
    val text = 0xFFECEEF3.toInt(); val muted = 0xFFA3AAB8.toInt(); val red = 0xFFFF4D5A.toInt(); val soft = 0xFFFF7A84.toInt()
    val green = 0xFF3DD68C.toInt(); val amber = 0xFFFFB547.toInt()

    fun Context.dp(v: Float) = (v * resources.displayMetrics.density + 0.5f).toInt()
    fun Context.dp(v: Int) = dp(v.toFloat())

    fun Context.label(s: CharSequence, size: Float, color: Int = text, bold: Boolean = false, centre: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        if (centre) gravity = Gravity.CENTER
    }

    fun Context.box(fill: Int, radius: Int, stroke: Int = 0, wide: Int = 1) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat(); if (stroke != 0) setStroke(dp(wide), stroke)
    }

    /** The same box, with a ripple when it is tapped. */
    fun Context.tappable(fill: Int, radius: Int, stroke: Int = 0, wide: Int = 1) =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), box(fill, radius, stroke, wide), box(Color.WHITE, radius))

    fun Context.column(vararg v: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; v.forEach { addView(it) } }
    fun Context.row(vararg v: View) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; v.forEach { addView(it) } }

    fun size(w: Int, h: Int, weight: Float = 0f, left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(left, top, right, bottom) }
    const val FILL = -1
    const val WRAP = -2
}

/** Simple line drawings on a 24 x 24 grid. */
enum class Symbol {
    WAVES, QR, WIFI, USB, BACK, CHECK;

    fun draw(c: Canvas, x: Float, y: Float, side: Float, color: Int, thick: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = thick; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        c.save(); c.translate(x, y); c.scale(side / 24f, side / 24f)
        fun lines(vararg v: Float) = c.drawPath(Path().apply { moveTo(v[0], v[1]); for (i in 2 until v.size step 2) lineTo(v[i], v[i + 1]) }, p)
        fun arc(cx: Float, cy: Float, r: Float, from: Float, sweep: Float) = c.drawArc(cx - r, cy - r, cx + r, cy + r, from, sweep, false, p)
        when (this) {
            WAVES -> {
                arc(12f, 12f, 6.4f, 140f, 80f); arc(12f, 12f, 6.4f, -40f, 80f); arc(12f, 12f, 10.4f, 136f, 88f); arc(12f, 12f, 10.4f, -44f, 88f)
                p.style = Paint.Style.FILL_AND_STROKE
                c.drawPath(Path().apply { moveTo(10.4f, 9.4f); lineTo(14.8f, 12f); lineTo(10.4f, 14.6f); close() }, p)
            }
            QR -> {
                lines(3f, 8f, 3f, 3f, 8f, 3f); lines(16f, 3f, 21f, 3f, 21f, 8f); lines(21f, 16f, 21f, 21f, 16f, 21f); lines(8f, 21f, 3f, 21f, 3f, 16f)
                c.drawRect(7.5f, 7.5f, 10f, 10f, p); c.drawRect(14f, 7.5f, 16.5f, 10f, p); c.drawRect(7.5f, 14f, 10f, 16.5f, p); lines(14f, 16.5f, 14f, 14f, 16.5f, 14f); c.drawPoint(16.5f, 16.5f, p)
            }
            WIFI -> { arc(12f, 19f, 13.5f, -134f, 88f); arc(12f, 19f, 8.7f, -134f, 88f); arc(12f, 19f, 4f, -134f, 88f); c.drawPoint(12f, 19.3f, p) }
            USB -> { lines(9f, 3f, 9f, 8f); lines(15f, 3f, 15f, 8f); lines(7f, 8f, 17f, 8f); lines(7f, 8f, 7f, 12f); lines(17f, 8f, 17f, 12f); arc(12f, 12f, 5f, 0f, 180f); lines(12f, 17f, 12f, 21f) }
            BACK -> lines(15f, 5f, 8f, 12f, 15f, 19f)
            CHECK -> lines(5f, 12.5f, 10f, 17.5f, 19f, 7f)
        }
        c.restore()
    }
}

@SuppressLint("ViewConstructor")
class SymbolView(c: Context, private val s: Symbol, private val color: Int, private val thick: Float = 2f) : View(c) {
    override fun onDraw(c: Canvas) { val d = min(width, height).toFloat(); s.draw(c, (width - d) / 2, (height - d) / 2, d, color, thick) }
}

/** The one big round button. Drawn once, so it costs nothing while you play. */
class BigButton(c: Context) : View(c) {
    var title = ""; private set
    private var symbol = Symbol.WAVES
    private var live = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init { isClickable = true; isFocusable = true }

    /** [live]: a green ring that only shows the state, not a button. */
    fun set(title: String, symbol: Symbol, live: Boolean, colour: Int = Look.green) {
        if (this.title == title && this.symbol == symbol && this.live == live && ring == colour) return
        this.title = title; this.symbol = symbol; this.live = live; ring = colour; contentDescription = title; isClickable = !live; invalidate()
    }
    private var ring = Look.green

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

    override fun onDraw(c: Canvas) {
        val d = min(width, height).toFloat(); val x = width / 2f; val y = height / 2f; val u = d / 300f
        p.style = Paint.Style.STROKE
        if (live) {
            p.color = ring and 0x00FFFFFF or 0x1E000000; p.style = Paint.Style.FILL; c.drawCircle(x, y, 105 * u, p)
            p.color = ring; p.style = Paint.Style.STROKE; p.strokeWidth = 7 * u; c.drawCircle(x, y, 105 * u, p)
            symbol.draw(c, x - 54 * u, y - 54 * u, 108 * u, ring, 1.6f)
            return
        }
        p.color = 0xFF4A2129.toInt(); p.strokeWidth = 2 * u; c.drawCircle(x, y, 148 * u, p)
        p.style = Paint.Style.FILL; p.color = if (isPressed) 0xFFD93E4A.toInt() else Look.red; c.drawCircle(x, y, 123 * u, p)
        symbol.draw(c, x - 38 * u, y - 66 * u, 76 * u, Look.bg, 1.8f)
        p.color = Look.bg; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); p.textSize = 25 * u
        c.drawText(title, x, y + 52 * u, p)
    }
}
