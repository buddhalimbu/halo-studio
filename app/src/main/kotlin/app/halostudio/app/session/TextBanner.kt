package app.halostudio.app.session

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface

/** Renders banners and text overlays to bitmaps for IMAGE layers. */
object TextBanner {
    fun render(title: String, subtitle: String?, transparent: Boolean = false): Bitmap {
        val w = 1200; val h = if (transparent) 220 else 900
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (!transparent) {
            val bg = Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
                0xFF1A2550.toInt(), 0xFF5B2BC9.toInt(), Shader.TileMode.CLAMP) }
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER; textSize = 150f
            if (transparent) setShadowLayer(12f, 0f, 4f, 0xAA000000.toInt())
        }
        while (p.measureText(title) > w * 0.92f && p.textSize > 30f) p.textSize -= 6f
        val cy = if (subtitle == null) h / 2f + p.textSize / 3f else h * 0.48f
        c.drawText(title, w / 2f, cy, p)
        if (subtitle != null) {
            p.textSize = 54f; p.typeface = Typeface.DEFAULT; p.color = 0xCCFFFFFF.toInt()
            c.drawText(subtitle, w / 2f, h * 0.62f, p)
        }
        return bmp
    }
}
