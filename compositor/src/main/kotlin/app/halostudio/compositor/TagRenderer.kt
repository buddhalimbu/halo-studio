package app.halostudio.compositor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import app.halostudio.core.FacecamFrame
import app.halostudio.core.FrameStyle
import kotlin.math.max
import kotlin.math.min

/** The facecam's name tag, in the look of its frame. */
object TagRenderer {
    fun render(f: FacecamFrame, heightPx: Int, maxWidthPx: Int): Bitmap {
        val h = max(12, heightPx).toFloat()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = h * 0.52f
        }
        val pad = h * 0.55f
        val room = max(h, maxWidthPx - 2 * pad)
        val text = TextUtils.ellipsize(f.tag.trim(), paint, room, TextUtils.TruncateAt.END).toString()
        val w = max(h, min(maxWidthPx.toFloat(), paint.measureText(text) + 2 * pad))
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val line = max(1.5f, h * 0.06f)
        val r = RectF(line / 2, line / 2, bmp.width - line / 2, bmp.height - line / 2)
        val round = if (f.style == FrameStyle.GAMING) 0f else r.height() / 2
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = line; color = Color.TRANSPARENT }
        paint.color = Color.WHITE
        when (f.style) {
            FrameStyle.NEON -> { fill.color = Color.rgb(5, 20, 28); edge.color = f.color }
            FrameStyle.GRADIENT -> { fill.color = Color.WHITE; paint.color = Color.rgb(22, 24, 31) }
            FrameStyle.GAMING -> { fill.color = f.color; paint.color = onColour(f.color) }
            FrameStyle.GOLD -> {
                fill.shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(255, 233, 163), Color.rgb(207, 154, 52), Shader.TileMode.CLAMP)
                edge.color = Color.rgb(123, 83, 15); paint.color = Color.rgb(59, 38, 4)
            }
            FrameStyle.LIGHTS, FrameStyle.ENERGY -> { fill.color = Color.rgb(8, 10, 20); edge.color = f.color }
            FrameStyle.NEPAL -> { fill.color = Color.rgb(200, 16, 46); edge.color = Color.WHITE }
            FrameStyle.DRAGON -> { fill.color = Color.rgb(4, 60, 44); edge.color = Color.rgb(255, 213, 106) }
            FrameStyle.NEPALI -> { fill.color = Color.rgb(20, 48, 110); edge.color = Color.WHITE }
            else -> fill.color = Color.argb(170, 0, 0, 0)
        }
        c.drawRoundRect(r, round, round, fill)
        c.drawRoundRect(r, round, round, edge)
        val fm = paint.fontMetrics
        c.drawText(text, (bmp.width - paint.measureText(text)) / 2f, bmp.height / 2f - (fm.ascent + fm.descent) / 2f, paint)
        return bmp
    }

    private fun onColour(c: Int) =
        if (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c) > 160) Color.rgb(16, 18, 24) else Color.WHITE
}
