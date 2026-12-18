package app.halostudio.compositor

import app.halostudio.core.FitMode
import app.halostudio.core.Layer
import kotlin.math.max
import kotlin.math.min

/** Where a layer is drawn (output pixels, top-left origin) and which part of the source it samples (0..1, top-left origin). */
data class DrawPlan(
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
    val u0: Float, val v0: Float, val u1: Float, val v1: Float,
)

object Geometry {

    /**
     * Pure maths, no GL: works out the quad and the texture window for one layer.
     * srcW/srcH = real picture size of the source (0 if unknown yet: treated as the box aspect).
     */
    fun plan(layer: Layer, srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): DrawPlan {
        val bx0 = layer.box.left * canvasW
        val by0 = layer.box.top * canvasH
        val bx1 = layer.box.right * canvasW
        val by1 = layer.box.bottom * canvasH
        val boxW = max(1f, bx1 - bx0)
        val boxH = max(1f, by1 - by0)
        val boxAspect = boxW / boxH

        val c = layer.crop
        val cw = max(0.01f, c.width)
        val ch = max(0.01f, c.height)
        val contentAspect = if (srcW > 0 && srcH > 0) (srcW * cw) / (srcH * ch) else boxAspect

        // start from the cropped area
        var u0 = c.left; var u1 = c.right; var v0 = c.top; var v1 = c.bottom
        var qx0 = bx0; var qy0 = by0; var qx1 = bx1; var qy1 = by1

        when (layer.fit) {
            FitMode.STRETCH -> Unit
            FitMode.FILL -> {
                if (contentAspect > boxAspect) {          // source wider: trim left/right
                    val keep = boxAspect / contentAspect
                    val slack = cw * (1f - keep)
                    u0 = c.left + slack * (0.5f + 0.5f * layer.panX.coerceIn(-1f, 1f))
                    u1 = u0 + cw * keep
                } else if (contentAspect < boxAspect) {   // source taller: trim top/bottom
                    val keep = contentAspect / boxAspect
                    val slack = ch * (1f - keep)
                    v0 = c.top + slack * (0.5f + 0.5f * layer.panY.coerceIn(-1f, 1f))
                    v1 = v0 + ch * keep
                }
            }
            FitMode.FIT -> {
                if (contentAspect > boxAspect) {
                    val h = boxW / contentAspect
                    qy0 = by0 + (boxH - h) / 2f; qy1 = qy0 + h
                } else {
                    val w = boxH * contentAspect
                    qx0 = bx0 + (boxW - w) / 2f; qx1 = qx0 + w
                }
            }
        }

        // zoom shrinks the sampled window; pan chooses where it sits
        val z = layer.zoom.coerceIn(1f, 8f)
        if (z > 1f) {
            val w = (u1 - u0); val h = (v1 - v0)
            val nw = w / z; val nh = h / z
            u0 += (w - nw) * (0.5f + 0.5f * layer.panX.coerceIn(-1f, 1f)); u1 = u0 + nw
            v0 += (h - nh) * (0.5f + 0.5f * layer.panY.coerceIn(-1f, 1f)); v1 = v0 + nh
        }

        if (layer.mirror) { val t = u0; u0 = u1; u1 = t }
        return DrawPlan(qx0, qy0, qx1, qy1, clamp01(u0), clamp01(v0), clamp01(u1), clamp01(v1))
    }

    private fun clamp01(f: Float) = min(1f, max(0f, f))
}
