package app.halostudio.compositor

import app.halostudio.core.FitMode
import app.halostudio.core.Layer
import kotlin.math.max
import kotlin.math.min

/**
 * Where a layer is drawn (output pixels, top-left origin) and which part of the upright source
 * picture it samples (0..1, top-left origin, after rotation, before mirroring is undone).
 */
data class DrawPlan(
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
    val u0: Float, val v0: Float, val u1: Float, val v1: Float,
) {
    /** Box actually covered, which is smaller than the layer box in FIT mode. */
    val width get() = x1 - x0
    val height get() = y1 - y0
}

object Geometry {

    /**
     * Pure maths, no GL. [srcW] x [srcH] = upright source picture size before rotation
     * (0 if not known yet: then the box aspect is assumed).
     */
    fun plan(layer: Layer, srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): DrawPlan {
        val bx0 = layer.box.left * canvasW
        val by0 = layer.box.top * canvasH
        val bx1 = layer.box.right * canvasW
        val by1 = layer.box.bottom * canvasH
        val boxW = max(1f, bx1 - bx0)
        val boxH = max(1f, by1 - by0)
        val boxAspect = boxW / boxH

        val turned = layer.rotation == 90 || layer.rotation == 270
        val picW = if (turned) srcH else srcW
        val picH = if (turned) srcW else srcH

        val c = layer.crop
        val cw = max(0.01f, c.width)
        val ch = max(0.01f, c.height)
        val contentAspect = if (picW > 0 && picH > 0) (picW * cw) / (picH * ch) else boxAspect
        val panX = layer.panX.coerceIn(-1f, 1f)
        val panY = layer.panY.coerceIn(-1f, 1f)

        var u0 = c.left; var u1 = c.right; var v0 = c.top; var v1 = c.bottom
        var qx0 = bx0; var qy0 = by0; var qx1 = bx1; var qy1 = by1

        when (layer.fit) {
            FitMode.STRETCH -> Unit
            FitMode.FILL -> if (contentAspect > boxAspect) {        // picture wider: trim the sides
                val keep = boxAspect / contentAspect
                u0 = c.left + cw * (1f - keep) * (0.5f + 0.5f * panX)
                u1 = u0 + cw * keep
            } else if (contentAspect < boxAspect) {                   // picture taller: trim top and bottom
                val keep = contentAspect / boxAspect
                v0 = c.top + ch * (1f - keep) * (0.5f + 0.5f * panY)
                v1 = v0 + ch * keep
            }
            // fillAmount slides from Fit (0: whole picture, space around it) to Fill (1: box filled, edges cut)
            FitMode.FIT -> {
                val t = layer.fillAmount.coerceIn(0f, 1f)
                if (contentAspect > boxAspect) {               // picture wider than the box
                    val h = boxW / contentAspect + t * (boxH - boxW / contentAspect)
                    qy0 = by0 + (boxH - h) / 2f; qy1 = qy0 + h
                    val keep = boxW / (h * contentAspect)
                    if (keep < 0.999f) {
                        u0 = c.left + cw * (1f - keep) * (0.5f + 0.5f * panX)
                        u1 = u0 + cw * keep
                    }
                } else {                                        // picture taller than the box
                    val w = boxH * contentAspect + t * (boxW - boxH * contentAspect)
                    qx0 = bx0 + (boxW - w) / 2f; qx1 = qx0 + w
                    val keep = boxH / (w / contentAspect)
                    if (keep < 0.999f) {
                        v0 = c.top + ch * (1f - keep) * (0.5f + 0.5f * panY)
                        v1 = v0 + ch * keep
                    }
                }
            }
        }

        // zoom narrows the sampled window; pan chooses where it sits
        val z = layer.zoom.coerceIn(1f, 8f)
        if (z > 1f) {
            val w = u1 - u0; val h = v1 - v0
            val nw = w / z; val nh = h / z
            u0 += (w - nw) * (0.5f + 0.5f * panX); u1 = u0 + nw
            v0 += (h - nh) * (0.5f + 0.5f * panY); v1 = v0 + nh
        }

        if (layer.mirror) { val t = u0; u0 = u1; u1 = t }
        return DrawPlan(qx0, qy0, qx1, qy1, clamp01(u0), clamp01(v0), clamp01(u1), clamp01(v1))
    }

    /** Letterboxes a canvas into a view: returns x, y, width, height of the viewport in view pixels. */
    fun fitViewport(canvasW: Int, canvasH: Int, viewW: Int, viewH: Int): IntArray {
        val s = min(viewW / canvasW.toFloat(), viewH / canvasH.toFloat())
        val w = (canvasW * s).toInt(); val h = (canvasH * s).toInt()
        return intArrayOf((viewW - w) / 2, (viewH - h) / 2, w, h)
    }

    private fun clamp01(f: Float) = min(1f, max(0f, f))
}
