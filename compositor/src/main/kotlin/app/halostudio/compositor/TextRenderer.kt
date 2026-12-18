package app.halostudio.compositor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import app.halostudio.core.TextStyle
import kotlin.math.max

/** Renders a text layer into a bitmap the size of its box, in output pixels. */
object TextRenderer {

    fun render(style: TextStyle, widthPx: Int, heightPx: Int): Bitmap {
        val w = max(1, widthPx); val h = max(1, heightPx)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        if (style.backgroundArgb != 0) canvas.drawColor(style.backgroundArgb)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.colorArgb
            typeface = Typeface.create(Typeface.DEFAULT, if (style.bold) Typeface.BOLD else Typeface.NORMAL)
            textSize = h * style.sizeFraction.coerceIn(0.1f, 1f)
            if (style.shadow) setShadowLayer(textSize * 0.08f, 0f, textSize * 0.04f, Color.argb(160, 0, 0, 0))
        }
        // shrink to fit the width, then ellipsize if still too long
        val pad = h * 0.15f
        var measured = paint.measureText(style.text)
        if (measured > w - 2 * pad && measured > 0) {
            paint.textSize = max(8f, paint.textSize * (w - 2 * pad) / measured)
            measured = paint.measureText(style.text)
        }
        val text = TextUtils.ellipsize(style.text, paint, w - 2 * pad, TextUtils.TruncateAt.END).toString()
        val fm = paint.fontMetrics
        val baseline = h / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, (w - paint.measureText(text)) / 2f, baseline, paint)
        return bmp
    }
}
