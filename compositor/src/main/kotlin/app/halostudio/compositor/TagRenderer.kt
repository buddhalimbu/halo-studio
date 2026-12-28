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
        val round = r.height() / 2
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = line; color = Color.TRANSPARENT }
        paint.color = Color.WHITE
        if (f.style == FrameStyle.F7) { fill.color = Color.rgb(179, 18, 46); edge.color = Color.WHITE }   // the Dhaka border's red
        else if (f.style.drawn) { fill.color = Color.rgb(13, 16, 24); edge.color = (f.color ?: 0xFFFFFF) or 0xFF000000.toInt() }
        else fill.color = Color.argb(170, 0, 0, 0)
        c.drawRoundRect(r, round, round, fill)
        c.drawRoundRect(r, round, round, edge)
        val fm = paint.fontMetrics
        c.drawText(text, (bmp.width - paint.measureText(text)) / 2f, bmp.height / 2f - (fm.ascent + fm.descent) / 2f, paint)
        return bmp
    }
}
